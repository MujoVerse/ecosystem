#!/usr/bin/env python3
"""Prepare source-pinned Booster K1/T1 walking exports without importing upstream code."""

import argparse
import ast
import hashlib
import json
from pathlib import Path
import sys
import urllib.request

import numpy as np
import torch
import onnx
import onnxruntime as ort

REVISION = "7bb1462e2ac742eba5c01659b815e2e99fbe617f"
REPOSITORY = "BoosterRobotics/booster_deploy"
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT.parent / "MinePilot/python"))


class FlatActor(torch.nn.Module):
    def __init__(self, actor):
        super().__init__()
        self.actor = actor

    def forward(self, observation):
        return self.actor(observation).reshape(-1)


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def literals(source, call):
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Call) and (
            isinstance(node.func, ast.Name) and node.func.id == call
            or isinstance(node.func, ast.Attribute) and node.func.attr == call
        ):
            result = {}
            for keyword in node.keywords:
                try:
                    result[keyword.arg] = ast.literal_eval(keyword.value)
                except (ValueError, TypeError):
                    pass
            return result
    raise ValueError("Missing pinned source call " + call)


def class_literals(source, name):
    node = next(n for n in ast.parse(source).body if isinstance(n, ast.ClassDef) and n.name == name)
    result = {}
    for item in node.body:
        if isinstance(item, ast.AnnAssign) and item.value is not None:
            try:
                result[item.target.id] = ast.literal_eval(item.value)
            except (ValueError, TypeError):
                pass
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--fetch", action="store_true", help="Fetch only fixed-revision blobs missing from the source cache")
    args = parser.parse_args()
    cache = args.out / "source"
    manifest = cache / "git-tree.json"
    if not manifest.exists():
        if not args.fetch:
            raise ValueError("Missing pinned source tree; use --fetch once")
        with urllib.request.urlopen(f"https://api.github.com/repos/{REPOSITORY}/git/trees/{REVISION}?recursive=1", timeout=60) as response:
            write(manifest, json.load(response))
    tree = json.loads(manifest.read_text("utf-8"))
    if tree["sha"] != REVISION or tree.get("truncated"):
        raise ValueError("Wrong or incomplete upstream tree")
    blobs = {item["path"]: item for item in tree["tree"] if item["type"] == "blob"}

    def source(name):
        path = cache / name
        if not path.exists():
            if not args.fetch:
                raise FileNotFoundError(path)
            with urllib.request.urlopen(f"https://raw.githubusercontent.com/{REPOSITORY}/{REVISION}/{name}", timeout=120) as response:
                content = response.read()
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)
        content = path.read_bytes()
        git_hash = hashlib.sha1(b"blob "+str(len(content)).encode()+b"\0"+content).hexdigest()
        if git_hash != blobs[name]["sha"]:
            raise ValueError("Pinned Git blob mismatch: " + name)
        return path

    common = source("tasks/locomotion/locomotion.py").read_text("utf-8")
    base_policy = class_literals(common, "T1LocomotionPolicyCfg")
    controller = source("booster_deploy/controllers/controller_cfg.py").read_text("utf-8")
    timing = class_literals(controller, "ControllerCfg")
    velocity = class_literals(controller, "VelocityCommandCfg")
    source("booster_deploy/utils/policy_runner.py")
    source("booster_deploy/controllers/mujoco_controller.py")
    licence = source("LICENSE").read_text("utf-8")
    torch.set_num_threads(1)
    receipts = []
    for robot in ("k1", "t1"):
        target = args.out / robot
        target.mkdir(parents=True, exist_ok=True)
        config_path = source(f"tasks/locomotion/robots/{robot}/__init__.py")
        config = config_path.read_text("utf-8")
        base = literals(source(f"booster_deploy/robots/{robot}.py").read_text("utf-8"), "RobotCfg")
        overrides = literals(config, "replace")
        policy_config = dict(base_policy)
        if robot == "k1":
            policy_config.update(class_literals(common, "K1LocomotionPolicyCfg"))
        policy_config.update(literals(config, "K1LocomotionPolicyCfg" if robot == "k1" else "T1LocomotionPolicyCfg"))
        command = dict(velocity, **literals(config, "VelocityCommandCfg"))
        model_path = source(f"tasks/locomotion/robots/{robot}/models/{robot}_walk.pt")
        model = torch.jit.load(str(model_path), map_location="cpu").eval()
        network = model.actor if policy_config["use_actor_module"] else model
        network.eval()
        baseline = json.loads((ROOT / f"packs/{robot}/assets/mujobots/robots/booster_{robot}/policy.json").read_text("utf-8"))
        joints = base["joint_names"]
        if joints != baseline["joints"]:
            raise ValueError("Official robot joint order differs from the accepted serial plant")
        selected = policy_config["policy_joint_names"]
        robot_config = dict(base, **overrides)
        defaults = robot_config["default_joint_pos"]
        kp = robot_config["joint_stiffness"]
        kd = robot_config["joint_damping"]
        effort = robot_config["effort_limit"]
        width = (9+3*len(selected))*policy_config["actor_obs_history_length"]
        example = torch.zeros(width, dtype=torch.float32)
        network = torch.jit.trace(FlatActor(network), example).eval()
        output = target / "official-walk.onnx"
        with torch.inference_mode():
            torch.onnx.export(network, (example,), str(output), input_names=["obs"], output_names=["continuous_actions"],
                              opset_version=17, dynamo=False)
        graph = onnx.load(str(output))
        onnx.checker.check_model(graph)
        session = ort.InferenceSession(str(output), providers=["CPUExecutionProvider"])
        rng = np.random.default_rng(317)
        parity, maximum = [], 0
        with torch.inference_mode():
            for scale in (0, .1, .5, 1, 3):
                obs = (rng.standard_normal(width)*scale).astype("float32")
                expected = network(torch.from_numpy(obs)).numpy().reshape(-1)
                actual = session.run(None, {"obs": obs})[0].reshape(-1)
                error = float(np.max(np.abs(expected-actual)))
                maximum = max(maximum, error)
                if not np.allclose(expected, actual, atol=3e-4, rtol=1e-4):
                    raise ValueError("Official network conversion parity failed")
                parity.append({"observation": obs.tolist(), "action": expected.tolist()})
        bias = [0]*len(selected)
        if policy_config["arm_action_fix_joint_name"]:
            bias[selected.index(policy_config["arm_action_fix_joint_name"])] = -policy_config["arm_action_fix_offset"]
        limits = [
            [-(command.get("vx_backward_max") or command["vx_max"]), command.get("vx_forward_max") or command["vx_max"]],
            [-command["vy_max"], command["vy_max"]], [-command["vyaw_max"], command["vyaw_max"]]]
        dt = timing["policy_dt"]
        spec = {**baseline,
            "default": {"keyframe": "home", "joint_pos": defaults, "root_pose": [0, 0, .6 if robot == "k1" else .72, 1, 0, 0, 0]},
            "control_dt": dt, "initial_inference": "immediate",
            "observation": {"state_dtype": "float32", "history": {"length": policy_config["actor_obs_history_length"],
                "init": policy_config["history_init"]}, "clip": [-policy_config["clip_observation"], policy_config["clip_observation"]],
                "terms": [{"term": "base_ang_vel"}, {"term": "projected_gravity"}, {"term": "command"},
                          {"term": "joint_pos_rel", "joints": selected},
                          {"term": "joint_vel", "joints": selected, "scale": policy_config["obs_dof_vel_scale"]},
                          {"term": "last_action"}]},
            "action": {"joints": selected, "scale": policy_config["action_scale"], "bias": bias,
                "offset": [defaults[joints.index(j)] for j in selected], "dtype": "float32",
                "clip": [-policy_config["clip_action"], policy_config["clip_action"]], "filter": policy_config["action_filter"]},
            "actuation": {"type": "pd", "actuators": baseline["actuation"]["actuators"], "kp": kp, "kd": kd, "effort": effort},
            "commands": [{"name": name, "limits": bounds} for name, bounds in zip(("vx", "vy", "yaw"), limits)],
            "models": [{"file": "official/official-walk.onnx", "input": "obs", "output": "continuous_actions",
                        "input_shape": [width], "output_shape": [len(selected)], "input_dtype": "float32", "output_dtype": "float32"}],
            "reference": {"implementation": f"booster-{robot}-walk-v1", "physics_dt": .002,
                          "repository": REPOSITORY, "revision": REVISION},
            "gait": {"provider": "booster-official", "revision": REVISION},
        }
        spec.pop("ball_skill", None)
        spec.pop("parity", None)
        write(target / "policy.json", spec)
        write(target / "network-parity.json", parity)
        (target / "LICENSE").write_text(licence, encoding="utf-8")
        receipt = {"robot": robot, "revision": REVISION, "source_model_sha256": sha(model_path.read_bytes()),
                   "onnx_sha256": sha(output.read_bytes()), "maximumTorchOnnxError": maximum,
                   "policy_sha256": sha((target / "policy.json").read_bytes()),
                   "inputWidth": width, "outputWidth": len(selected),
                   "sourceConfigSha256": sha(config_path.read_bytes()),
                   "policyConfig": policy_config, "controllerTiming": timing, "commandLimits": limits}
        write(target / "conversion.json", receipt)
        receipts.append(receipt)
        print(robot, "official export", width, "->", len(selected), "max error", maximum, flush=True)
    write(args.out / "source-manifest.json", {
        "repository": REPOSITORY, "revision": REVISION,
        "files": [{"path": p.relative_to(cache).as_posix(), "sha256": sha(p.read_bytes())}
                  for p in sorted(cache.rglob("*")) if p.is_file() and p.name != manifest.name],
        "exports": receipts, "torch": torch.__version__, "onnx": onnx.__version__, "onnxruntime": ort.__version__})


if __name__ == "__main__":
    main()
