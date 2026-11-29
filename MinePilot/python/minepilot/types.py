"""Wire types. Coordinates are Minecraft Y-up; body +X is forward, +Y is left."""
from __future__ import annotations
from typing import Any, TypedDict


class _RobotOptional(TypedDict, total=False):
    motion_profile: str
    football: dict[str, Any]


class Robot(_RobotOptional):
    uuid: str
    name: str
    type: str
    position: list[float]
    dimension: str
    loaded: bool
    capabilities: dict[str, Any]
    controlled_by: str


class Observation(TypedDict):
    robot: str
    root_position: list[float]
    yaw: float
    local_vx: float
    local_vy: float
    upright: float
    physics_steps: int
    world_substeps: int
    native_step: int
    native_time: float
    head_yaw: float
    head_pitch: float
    yaw_rate: float
    recovery: dict[str, Any]
    proprioception: dict[str, Any] | None


class Event(TypedDict):
    v: int
    type: str
    robot: str
    event: str
    data: dict[str, Any]


class BodyPose(TypedDict):
    name: str
    position: list[float]
    quaternion: list[float]


class BodyPoseFrame(TypedDict):
    robot: str
    model_id: str
    dimension: str
    native_step: int
    sim_time: float
    sampled_at_unix_ns: int
    frame: str
    quaternion_order: str
    phase: str
    scene_anchor_mc: list[float]
    bodies: list[BodyPose]
    # Added by the SDK, not transmitted by the server:
    received_at_unix_ns: int
    json_bytes: int


class RobotModel(TypedDict):
    robot: str
    asset_id: str
    model_id: str
    mjcf_path: str
    mjcf_sha256: str
    root_body: str
    body_names: list[str]
    joint_names: list[str]
    mjcf_inputs: dict[str, str]
    name_order: str
    frame: str
    quaternion_order: str
    body_pose_phase: str
    physics_dt: float
    body_pose_hz: int
