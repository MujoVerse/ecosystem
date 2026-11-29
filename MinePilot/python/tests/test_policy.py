import copy
import json
from types import SimpleNamespace

import numpy as np
import pytest

from minepilot._policy_spec import validate_spec
from minepilot.packs import PackError
from minepilot.policy import ActionTransform, ObservationBuilder, Policy, check


@pytest.fixture
def spec():
    return {
        "format": "mujobots-policy", "version": 1, "kind": "policy", "id": "fixture",
        "mjcf": "model.xml", "model_files": ["model.xml"], "joints": ["left", "right"],
        "bodies": ["trunk"], "root_body": "trunk", "mass": 1,
        "default": {"keyframe": "home", "root_pose": [0, 0, .35, 1, 0, 0, 0], "joint_pos": [.1, -.2]},
        "control_dt": .02,
        "observation": {"state_dtype": "float64", "history": {"length": 2, "init": "repeat"},
                        "terms": [{"term": t} for t in ("base_lin_vel", "base_ang_vel", "projected_gravity",
                                                       "joint_pos_rel", "joint_vel", "last_action", "command")]},
        "action": {"joints": ["left", "right"], "scale": .5, "offset": [.1, -.2]},
        "actuation": {"type": "position", "actuators": ["left_motor", "right_motor"]},
        "commands": [{"name": n, "limits": [-1, 1]} for n in ("vx", "vy", "yaw")],
        "models": [{"file": "policy.onnx", "input": "obs", "output": "actions", "input_shape": [1, 36]}],
    }


def state():
    return {"root": np.array([0, 0, .35, 1, 0, 0, 0, 0, 0, 0, 0, 0, 2.]),
            "q": np.array([.1, -.2]), "dq": np.array([.3, -.4])}


def test_schema_and_offset_default(spec):
    assert validate_spec(spec) == 36
    del spec["action"]["offset"]
    assert validate_spec(spec) == 36
    action, targets = ActionTransform(spec).apply([1, -1])
    np.testing.assert_array_equal(action, [1, -1])
    np.testing.assert_array_equal(targets, [.5, -.5])


@pytest.mark.parametrize("change", [
    lambda s: s.update(model_files=[]),
    lambda s: s.update(control_dt=.003),
    lambda s: s["observation"]["terms"][0].update(term="unregistered"),
    lambda s: s["observation"]["terms"][0].update(joints=["left"]),
    lambda s: s["observation"]["terms"][3].update(joints=["missing"]),
    lambda s: s["observation"]["terms"][3].update(joints=["left", "left"]),
    lambda s: s["observation"]["terms"][3].update(joints=[]),
    lambda s: s["observation"].update(history={"length": 0}),
    lambda s: s["action"].update(scale=float("nan")),
    lambda s: s["action"].update(clip=[1, -1]),
    lambda s: s["action"].update(filter=0),
    lambda s: s["models"][0].update(input_shape=[1, 35]),
    lambda s: s["commands"][1].update(limits=[-.2, 1]),
])
def test_schema_rejects_contract_mismatches(spec, change):
    change(spec)
    with pytest.raises(PackError, match="policy"):
        validate_spec(spec)


def test_scalar_default_is_expanded_like_java(spec):
    spec["default"]["joint_pos"] = 0.0
    assert validate_spec(spec) == 36
    np.testing.assert_array_equal(ObservationBuilder(spec).default, [0, 0])
    _, targets = ActionTransform(spec).apply([1, -1])
    np.testing.assert_array_equal(targets, [.6, -.7])


@pytest.mark.parametrize("root", ["/tmp/outside/", "../outside/", "robots/other/"])
def test_policy_cli_confines_root_before_materializing(tmp_path, root, monkeypatch):
    from minepilot.packs import RobotPack
    manifest = tmp_path / "assets/mujobots/packs/fixture.json"
    manifest.parent.mkdir(parents=True)
    manifest.write_text(json.dumps({"robots": [{"id": "fixture", "kind": "policy", "root": root}]}))

    def unexpected(*args):
        pytest.fail("Unsafe roots must be rejected before materialization")

    monkeypatch.setattr(RobotPack, "directory", unexpected)
    with pytest.raises(PackError, match="unsafe path|root must match"):
        Policy(tmp_path)


def test_imu_site_velocity_and_repeat_history(spec):
    spec["observation"]["imu"] = {"position": [.1, .2, 0], "quaternion": [1, 0, 0, 0]}
    builder = ObservationBuilder(spec)
    first = builder.build(state(), [0, 0], [.5, 0, 0])
    np.testing.assert_array_equal(first[:3], np.array([-.4, .2, 0], dtype=np.float32))
    np.testing.assert_array_equal(first[:18], first[18:])
    second = builder.build(state(), [1, -1], [0, 0, 0])
    np.testing.assert_array_equal(second[:18], first[:18])
    np.testing.assert_array_equal(second[-5:-3], [1, -1])


def test_nonidentity_float32_imu_shared_java_fixture():
    from pathlib import Path
    fixtures = Path(__file__).parent / "fixtures"
    spec = json.loads((fixtures / "policy-spec.json").read_text())
    frame = json.loads((fixtures / "policy-imu-parity.json").read_text())
    spec["observation"]["state_dtype"] = "float32"
    spec["observation"]["imu"]["quaternion"] = frame["imu"]
    actual = ObservationBuilder(spec).build(frame, frame["last_action"], frame["command"])
    np.testing.assert_array_equal(actual, np.tile(np.asarray(frame["expected_frame"], dtype=np.float32), 2))


def test_term_history_order_scale_clip_and_action_mapping(spec):
    spec["observation"]["terms"] = [{"term": "joint_vel", "joints": ["right", "left"],
                                    "scale": [2, 3], "clip": [-1, 1],
                                    "history": {"length": 2, "init": "zeros"}}]
    spec["observation"]["history"] = {"length": 1}
    spec["models"][0]["input_shape"] = [4]
    assert validate_spec(spec) == 4
    result = ObservationBuilder(spec).build(state(), [0, 0], [0, 0, 0])
    np.testing.assert_array_equal(result, np.array([0, 0, -.8, .9], dtype=np.float32))
    spec["action"] = {"joints": ["right"], "scale": .25, "offset": [-.2], "bias": [-.2],
                      "clip": [-1, 1], "filter": .8, "dtype": "float32"}
    transform = ActionTransform(spec)
    action, targets = transform.apply([2])
    np.testing.assert_array_equal(action, [1])
    np.testing.assert_allclose(targets, [.1, -.04], rtol=0, atol=2e-8)


@pytest.mark.parametrize("bad", [float("nan"), float("inf")])
def test_nonfinite_inference_is_rejected(spec, bad):
    with pytest.raises(PackError, match="non-finite"):
        ActionTransform(spec).apply([bad, 0])


@pytest.mark.parametrize("field,bad", [
    ("observation", np.full(36, np.nan)),
    ("observation", np.zeros((1, 36))),
    ("action", np.array([np.nan, 0])),
    ("targets", np.zeros(1)),
])
def test_parity_rejects_nonfinite_and_broadcast_shapes(spec, field, bad, monkeypatch):
    from minepilot import _policy_reference
    frame = {**state(), "last_action": np.zeros(2), "command": np.zeros(3)}
    frame["observation"] = ObservationBuilder(spec).build(frame, frame["last_action"], frame["command"])
    frame["action"], frame["targets"] = ActionTransform(spec).apply(np.zeros(2))
    expected = copy.deepcopy(frame)

    class Reference:
        def __init__(self, *args):
            pass

        def observation(self, *args):
            return expected["observation"]

        def targets(self, *args):
            return expected["action"], expected["targets"]

    monkeypatch.setattr(_policy_reference, "Reference", Reference)
    policy = SimpleNamespace(np=np, spec=spec, model=None, data=None,
                             set_state=lambda value: None, infer=lambda value: np.zeros(2))
    frame[field] = bad
    with pytest.raises(PackError, match="identical shapes and finite"):
        check(policy, [frame], java=True)
