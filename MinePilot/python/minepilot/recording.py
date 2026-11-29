"""Read MujoBots trajectory exports with NumPy and the Python standard library only.

Importable independently of the MinePilot network client. Numeric arrays are 2-D,
name vectors 1-D; poses use MuJoCo Z-up and WXYZ, as described in meta.
"""
from dataclasses import dataclass
import json
from pathlib import Path, PurePosixPath, PureWindowsPath
from typing import Any

import numpy as np


@dataclass(frozen=True)
class Recording:
    time: np.ndarray
    native_step: np.ndarray
    root_pose: np.ndarray
    qpos: np.ndarray
    qvel: np.ndarray
    action: np.ndarray
    action_valid: np.ndarray
    walk_command: np.ndarray
    foot_wrench: np.ndarray
    recovery: np.ndarray
    policy: np.ndarray
    body_pose: np.ndarray
    reference_id: np.ndarray
    reference_frame: np.ndarray
    joint_names: np.ndarray
    body_names: np.ndarray
    foot_names: np.ndarray
    meta: dict[str, Any]

    def __len__(self) -> int:
        return self.qpos.shape[0]


def resolve_model_path(meta: dict[str, Any], asset_root: str | Path | None = None,
                       model_path: str | Path | None = None) -> Path:
    """Resolve a portable assets/mujobots path or a legacy absolute extraction path.

    An explicit model_path overrides metadata; the caller must still verify SHA-256.
    No original user's home directory is needed for new recordings.
    """
    if model_path is not None:
        return Path(model_path)
    saved = Path(meta["model_path"])
    # A legacy recording may have been written on a different operating system.
    if PurePosixPath(meta["model_path"]).is_absolute() or PureWindowsPath(meta["model_path"]).is_absolute():
        return saved
    if asset_root is None:
        raise ValueError("Relative model_path requires asset_root (the assets/mujobots directory)")
    return Path(asset_root) / saved


def load_recording(path: str | Path) -> Recording:
    """Load an NPZ and its sibling ``<stem>.meta.json`` (v2 or legacy v1).

    Arrays own their data after the archive closes. Invalid/missing metadata,
    shape or dtype mismatches raise ValueError; filesystem errors propagate.
    Pickled arrays are never enabled.
    """
    path = Path(path)
    meta = json.loads(path.with_suffix(".meta.json").read_text(encoding="utf-8"))
    version = meta.get("format_version", 1)
    if version not in (1, 2) or meta.get("schema") != f"mujobots.recording.v{version}":
        raise ValueError("Unsupported MujoBots recording schema")
    if version == 2 and (meta.get("source") not in ("sim", "real") or "reference" not in meta):
        raise ValueError("v2 requires source and reference metadata")
    names = tuple(name for name in Recording.__dataclass_fields__ if name != "meta")
    fields = meta.get("fields", {})
    count = meta.get("frame_count")
    arrays = {}
    name_fields = {"joint_names", "body_names", "foot_names"}
    with np.load(path, allow_pickle=False) as archive:
        for name in names:
            if version == 1 and name in name_fields:
                arrays[name] = np.asarray(meta[name], dtype=str)
                continue
            if version == 1 and name in ("reference_id", "reference_frame"):
                arrays[name] = np.full((count, 1), -1, dtype="int64" if name == "reference_id" else "float64")
                continue
            if name not in archive or name not in fields:
                raise ValueError(f"Recording is missing field {name}")
            value = archive[name]
            field = fields[name]
            if (value.ndim != (1 if name in name_fields else 2) or list(value.shape) != field["shape"]
                    or (name not in name_fields and value.shape[0] != count)
                    or value.dtype != np.dtype(field["dtype"])):
                raise ValueError(f"Recording field {name} does not match metadata")
            if name in name_fields:
                if value.dtype.kind != "U" or value.tolist() != meta[name]:
                    raise ValueError(f"Recording field {name} does not match metadata names")
                if value.tolist() != sorted(value.tolist(), key=lambda s: s.encode("utf-8")):
                    raise ValueError(f"Recording field {name} is not in UTF-8 byte order")
            arrays[name] = value
    for name, width in (("qpos", len(arrays["joint_names"])), ("qvel", len(arrays["joint_names"])),
                        ("action", len(arrays["joint_names"])), ("body_pose", 7 * len(arrays["body_names"])),
                        ("foot_wrench", 6 * len(arrays["foot_names"]))):
        if arrays[name].shape[1] != width:
            raise ValueError(f"Recording field {name} does not match named axis width")
    # Pre-amendment v2 and v1 used scene-relative translations. Normalize their
    # arrays to the bridge's absolute world frame; preserve original provenance.
    if "coordinate_frame" not in meta and "scene_anchor_minecraft" in meta:
        x, y, z = meta["scene_anchor_minecraft"]
        for name in ("root_pose", "body_pose"):
            poses = arrays[name].copy().reshape(count, arrays[name].shape[1] // 7, 7)
            poses[:, :, :3] += [x, -z, y]
            arrays[name] = poses.reshape(arrays[name].shape)
    return Recording(**arrays, meta=meta)
