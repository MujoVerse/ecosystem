#!/usr/bin/env python3
"""Replay recorded qpos through an independent MuJoCo model, without advancing dynamics.

Run with .tools/exporter-venv/bin/python -I scripts/check-recording.py FILE.npz.
New model_path values are relative to assets/mujobots. Use --asset-root to select
that directory, or --model for an exact MJCF. Legacy absolute paths still work.
"""
import argparse
import hashlib
import json
from pathlib import Path

import mujoco
import numpy as np


def resolve_model(meta, model_path=None, asset_root=None):
    if model_path is not None:
        return Path(model_path)
    saved = Path(meta["model_path"])
    if saved.is_absolute():
        return saved  # Legacy recordings remain readable.
    root = Path(asset_root) if asset_root else Path(__file__).resolve().parents[1] / "build/resources/main/assets/mujobots"
    return root / saved


def compare(path, model_path=None, tolerance=1e-9, asset_root=None):
    path = Path(path)
    meta = json.loads(path.with_suffix(".meta.json").read_text())
    version = meta.get("format_version", 1)
    if version not in (1, 2) or meta.get("schema") != f"mujobots.recording.v{version}":
        raise ValueError("Unsupported recording format")
    model_path = resolve_model(meta, model_path, asset_root)
    digest = hashlib.sha256(model_path.read_bytes()).hexdigest()
    if digest != meta["model_file_sha256"]:
        raise ValueError("MJCF SHA-256 differs from the model used for recording")
    model = mujoco.MjModel.from_xml_path(str(model_path.resolve()))
    data = mujoco.MjData(model)
    root_id = mujoco.mj_name2id(model, mujoco.mjtObj.mjOBJ_BODY, meta["root_body"])
    if root_id < 0:
        raise ValueError("Root body missing from MJCF")
    root_joint = model.body_jntadr[root_id]
    if root_joint < 0 or model.jnt_type[root_joint] != mujoco.mjtJoint.mjJNT_FREE:
        raise ValueError("Root must have a free joint")
    root_address = model.jnt_qposadr[root_joint]
    joint_ids = [mujoco.mj_name2id(model, mujoco.mjtObj.mjOBJ_JOINT, name)
                 for name in meta["joint_names"]]
    body_ids = [mujoco.mj_name2id(model, mujoco.mjtObj.mjOBJ_BODY, name)
                for name in meta["body_names"]]
    if min(joint_ids + body_ids) < 0:
        raise ValueError("Recorded joint/body names missing from MJCF")
    if not all(model.jnt_type[index] in (mujoco.mjtJoint.mjJNT_HINGE, mujoco.mjtJoint.mjJNT_SLIDE)
               for index in joint_ids):
        raise ValueError("v1 recording joint columns must be scalar joints")
    maxima = {"root_position_m": 0., "root_quaternion": 0., "body_position_m": 0., "body_quaternion": 0.}
    # Reproduce the source scene's numerical origin while keeping the exported
    # arrays absolute. At GameTest world coordinates around 1e7, recursively
    # evaluating FK at a different origin introduces several float64 ULPs.
    origin = np.zeros(3)
    if meta.get("coordinate_frame") == "mujoco_world_z_up":
        anchor = np.asarray(meta.get("scene_anchor_minecraft", [0., 0., 0.]))
        origin = anchor[[0, 2, 1]] * [1, -1, 1]
    with np.load(path, allow_pickle=False) as frames:
        count = len(frames["qpos"])
        if count == 0:
            raise ValueError("Cannot validate an empty trajectory")
        for name in frames.files:
            if frames[name].dtype.kind in "fiu" and not np.isfinite(frames[name]).all():
                raise ValueError(f"Non-finite values in {name}")
        if version == 2:
            for name in ("joint_names", "body_names", "foot_names"):
                names = frames[name].tolist()
                if names != meta[name] or names != sorted(names, key=lambda s: s.encode("utf-8")):
                    raise ValueError(f"Inconsistent or unsorted {name}")
        qpos, roots, poses = frames["qpos"], frames["root_pose"], frames["body_pose"]
        for index, joints in enumerate(qpos):
            root = roots[index]
            local_root = root.copy()
            local_root[:3] -= origin
            data.qpos[root_address:root_address + 7] = local_root
            data.qpos[model.jnt_qposadr[joint_ids]] = joints
            mujoco.mj_forward(model, data)
            expected = poses[index].reshape(-1, 7)
            for prefix, position, rotation, recorded in (
                    ("root", data.xpos[root_id:root_id + 1], data.xquat[root_id:root_id + 1], root[None, :]),
                    ("body", data.xpos[body_ids], data.xquat[body_ids], expected)):
                position_error = np.max(np.abs((position + origin) - recorded[:, :3]))
                # q and -q describe the same rotation.
                quaternion_error = np.max(np.minimum(np.max(np.abs(rotation - recorded[:, 3:]), axis=1),
                                                     np.max(np.abs(rotation + recorded[:, 3:]), axis=1)))
                maxima[prefix + "_position_m"] = max(maxima[prefix + "_position_m"], float(position_error))
                maxima[prefix + "_quaternion"] = max(maxima[prefix + "_quaternion"], float(quaternion_error))
    return {"recording": str(path.resolve()), "model": str(model_path.resolve()), "model_sha256": digest,
            "format_version": version, "source": meta.get("source", "sim"),
            "mujoco_version": mujoco.__version__, "frames": count, "max_errors": maxima,
            "fk_origin_mujoco": origin.tolist(),
            "tolerance": tolerance, "passed": all(value <= tolerance for value in maxima.values())}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path)
    parser.add_argument("--model", type=Path)
    parser.add_argument("--asset-root", type=Path, help="Directory corresponding to assets/mujobots (default: build/resources/main/assets/mujobots)")
    parser.add_argument("--tolerance", type=float, default=1e-9)
    parser.add_argument("--output", type=Path, help="Optional JSON receipt")
    args = parser.parse_args()
    result = compare(args.recording, args.model, args.tolerance, args.asset_root)
    report = json.dumps(result, indent=2) + "\n"
    print(report, end="")
    if args.output:
        args.output.write_text(report)
    raise SystemExit(0 if result["passed"] else 1)


if __name__ == "__main__":
    main()
