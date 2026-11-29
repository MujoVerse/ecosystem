"""Independent source-spec implementations, not imports of deployment code.

These intentionally do not consume the generic observation terms or action
transforms. Pinned source names/revisions are recorded in each pack provenance.
"""
import numpy as np

K1_JOINTS = [
    "aaleft_shoulder_pitch_joint", "aaright_shoulder_pitch_joint",
    "left_hip_pitch_joint", "right_hip_pitch_joint",
    "left_shoulder_roll_joint", "right_shoulder_roll_joint",
    "left_hip_roll_joint", "right_hip_roll_joint",
    "left_elbow_pitch_joint", "right_elbow_pitch_joint",
    "left_hip_yaw_joint", "right_hip_yaw_joint",
    "left_elbow_yaw_joint", "right_elbow_yaw_joint",
    "left_knee_pitch_joint", "right_knee_pitch_joint",
    "left_ankle_pitch_joint", "right_ankle_pitch_joint",
    "left_ankle_roll_joint", "right_ankle_roll_joint",
]
K1_DEFAULT = np.array([0, 0, .2, -1.25, 0, -.5, .2, 1.25, 0, .5,
                       -.15, 0, 0, .3, -.15, 0, -.15, 0, 0, .3, -.15, 0], dtype=np.float32)
T1_JOINTS = [
    "left_shoulder_pitch_joint", "right_shoulder_pitch_joint", "waist_yaw_joint",
    "left_shoulder_roll_joint", "right_shoulder_roll_joint", "left_hip_pitch_joint", "right_hip_pitch_joint",
    "left_elbow_pitch_joint", "right_elbow_pitch_joint", "left_hip_roll_joint", "right_hip_roll_joint",
    "left_elbow_yaw_joint", "right_elbow_yaw_joint", "left_hip_yaw_joint", "right_hip_yaw_joint",
    "left_knee_pitch_joint", "right_knee_pitch_joint", "left_ankle_pitch_joint", "right_ankle_pitch_joint",
    "left_ankle_roll_joint", "right_ankle_roll_joint",
]
T1_DEFAULT = np.array([0, 0, .2, -1.3, 0, -.5, .2, 1.3, 0, .5, 0,
                       -.2, 0, 0, .4, -.2, 0, -.2, 0, 0, .4, -.2, 0], dtype=np.float32)


class Reference:
    def __init__(self, spec, model):
        self.kind = spec["reference"]["implementation"]
        if self.kind not in ("booster-k1-walk-v1", "booster-t1-walk-v1", "playground-go1-joystick-v1"):
            raise ValueError("No independent reference implementation for this policy")
        self.model = model
        self.history = None
        if self.kind.startswith("booster-"):
            self.official_k1 = self.kind == "booster-k1-walk-v1"
            self.default = K1_DEFAULT if self.official_k1 else T1_DEFAULT
            self.indices = [int(model.jnt_qposadr[model.joint(j).id]) - 7 for j in (K1_JOINTS if self.official_k1 else T1_JOINTS)]
            self.filtered = self.default.copy()
        else:
            self.default = model.key("home").qpos[7:].copy()

    def observation(self, data, previous, command):
        if self.kind == "playground-go1-joystick-v1":
            imu = data.site_xmat[self.model.site("imu").id].reshape(3, 3)
            return np.hstack((data.sensor("local_linvel").data, data.sensor("gyro").data,
                              imu.T @ np.array([0, 0, -1]), data.qpos[7:] - self.default,
                              data.qvel[6:], previous, command)).astype(np.float32)
        q, dq, quat = data.qpos.astype(np.float32), data.qvel.astype(np.float32), data.qpos[3:7].astype(np.float32)
        xyz, down = quat[1:], np.array([0, 0, -1], dtype=np.float32)
        t = np.cross(xyz, down) * 2
        gravity = down - quat[0] * t + np.cross(xyz, t)
        current = np.concatenate((dq[3:6], gravity, np.asarray(command, dtype=np.float32),
                                  q[7:][self.indices] - self.default[self.indices],
                                  dq[6:][self.indices] * np.float32(.1 if self.official_k1 else 1),
                                  np.asarray(previous, dtype=np.float32)))
        current = np.clip(current, -100, 100)
        if self.history is None:
            self.history = np.tile(current, (10, 1)) if self.official_k1 else np.zeros((10, len(current)), dtype=np.float32)
            self.history[-1] = current
        else:
            self.history = np.roll(self.history, -1, axis=0)
            self.history[-1] = current
        return self.history.flatten()

    def targets(self, raw):
        if self.kind == "playground-go1-joystick-v1":
            return raw.copy(), raw * .5 + self.default
        action = np.clip(raw, -100, 100)
        real = np.zeros(len(self.default), dtype=np.float32)
        real[self.indices] = action
        if self.official_k1:
            real[8] -= np.float32(.2)
        scale = np.zeros(len(self.default), dtype=np.float32)
        scale[self.indices] = .25
        desired = self.default + real * scale
        self.filtered += np.float32(.8 if self.official_k1 else 1) * (desired - self.filtered)
        return action, self.filtered.copy()
