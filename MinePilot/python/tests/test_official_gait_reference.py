from types import SimpleNamespace

import pytest

np = pytest.importorskip("numpy")
from minepilot._policy_reference import Reference, K1_DEFAULT, K1_JOINTS, T1_DEFAULT, T1_JOINTS


@pytest.mark.parametrize("robot", ["k1", "t1"])
def test_source_specific_joint_mapping_history_velocity_and_action_filter(robot):
    default = K1_DEFAULT if robot == "k1" else T1_DEFAULT
    selected = K1_JOINTS if robot == "k1" else T1_JOINTS
    from_order = {
        "k1": ["aahead_yaw_joint", "aahead_pitch_joint",
               "aaleft_shoulder_pitch_joint", "left_shoulder_roll_joint", "left_elbow_pitch_joint", "left_elbow_yaw_joint",
               "aaright_shoulder_pitch_joint", "right_shoulder_roll_joint", "right_elbow_pitch_joint", "right_elbow_yaw_joint"],
        "t1": ["aahead_yaw_joint", "aahead_pitch_joint",
               "left_shoulder_pitch_joint", "left_shoulder_roll_joint", "left_elbow_pitch_joint", "left_elbow_yaw_joint",
               "right_shoulder_pitch_joint", "right_shoulder_roll_joint", "right_elbow_pitch_joint", "right_elbow_yaw_joint", "waist_yaw_joint"],
    }[robot] + ["left_hip_pitch_joint", "left_hip_roll_joint", "left_hip_yaw_joint", "left_knee_pitch_joint",
                "left_ankle_pitch_joint", "left_ankle_roll_joint",
                "right_hip_pitch_joint", "right_hip_roll_joint", "right_hip_yaw_joint", "right_knee_pitch_joint",
                "right_ankle_pitch_joint", "right_ankle_roll_joint"]
    model = SimpleNamespace(jnt_qposadr=np.arange(len(default))+7,
                            joint=lambda name: SimpleNamespace(id=from_order.index(name)))
    spec = {"reference": {"implementation": "booster-"+robot+"-walk-v1"}}
    reference = Reference(spec, model)
    data = SimpleNamespace(qpos=np.r_[0, 0, .6, 1, 0, 0, 0, default+.05],
                           qvel=np.r_[0, 0, 0, .1, .2, .3, np.ones(len(default))])
    previous = np.zeros(len(selected), np.float32)
    first = reference.observation(data, previous, [.3, 0, 0]).reshape(10, -1)
    assert first.shape == (10, 9+3*len(selected))
    if robot == "k1":
        np.testing.assert_array_equal(first[0], first[-1])
    else:
        assert not first[:-1].any()
    np.testing.assert_allclose(first[-1, 9+len(selected):9+2*len(selected)], .1 if robot == "k1" else 1)
    raw, target = reference.targets(np.ones(len(selected), np.float32))
    np.testing.assert_array_equal(raw, np.ones(len(selected)))
    index = from_order.index(selected[0])
    assert target[index] == pytest.approx(default[index]+np.float32(.25*(.8 if robot == "k1" else 1)), abs=1e-7)
    if robot == "k1":
        assert target[8] == pytest.approx(.16, abs=1e-7)
    assert target[0] == 0 and target[1] == 0
