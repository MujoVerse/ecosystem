"""Source-derived serial-joint K1/T1 recovery math and offline reference state."""

import math


def gravity(quaternion):
    w, x, y, z = quaternion
    norm = w*w + x*x + y*y + z*z
    if not math.isfinite(norm) or norm < 1e-12:
        raise ValueError("Invalid recovery orientation")
    w, x, y, z = (value / math.sqrt(norm) for value in (w, x, y, z))
    return [-2*(x*z-w*y), -2*(y*z+w*x), -(1-2*(x*x+y*y))]


def observation(profile, direction, phase, joint_command, gravity_command, height_command,
                q, dq, quaternion, gyro, last_action):
    import numpy as np
    n = profile["dofs"]
    g = gravity(quaternion)
    error = np.asarray(joint_command, dtype=np.float32) - np.asarray(q, dtype=np.float32)
    position = np.asarray(np.asarray(q, dtype=np.float64) - profile["reference"], dtype=np.float32)
    velocity = np.asarray(np.clip(dq, -5, 5) * profile["velocity_scale"], dtype=np.float32)
    if n == 22:
        error[:2] = position[:2] = velocity[:2] = 0
    return np.concatenate((
        np.asarray([direction, phase], dtype=np.float32),
        np.asarray(gravity_command, dtype=np.float32) - np.asarray(g, dtype=np.float32),
        np.asarray([height_command], dtype=np.float32), error,
        np.asarray(g, dtype=np.float32), np.asarray(gyro, dtype=np.float32),
        position, velocity, np.asarray(last_action, dtype=np.float32),
    )).reshape(12 + 4*n)


def command(profile, direction, time, joint_command, action, previous_targets, q, dq):
    """Return original serial PVT and equivalent torque, without root assistance."""
    import numpy as np
    n = profile["dofs"]
    ankles = [n-8, n-7, n-2, n-1]
    measured = np.asarray(q, dtype=np.float32)
    desired = np.asarray(joint_command, dtype=np.float32) + np.asarray(action, dtype=np.float32)
    if n == 22:
        desired[:2] = 0
    kp = np.array(profile["kp"][direction], dtype=np.float64, copy=True)
    kd = np.asarray(profile["kd"], dtype=np.float64)
    if time < profile.get("prepare_seconds", 1 if n == 22 else .9):
        if time < .3:
            desired[ankles] = 0
            kp[:] = 0
            kp[ankles] = 60
        limit = np.float32(profile["control_dt"] * profile["prepare_velocity_limit"])
        desired = measured + np.clip(desired - measured, -limit, limit)
    alpha = np.float32(profile["smoothing"])
    smoothed = np.asarray(previous_targets, dtype=np.float32) * alpha
    smoothed += desired * np.float32(1 - profile["smoothing"])
    smoothed = np.clip(smoothed, np.asarray(profile["q_min"], dtype=np.float32) - np.float32(.1),
                       np.asarray(profile["q_max"], dtype=np.float32) + np.float32(.1))
    effort = np.asarray(profile["effort"], dtype=np.float64)
    bound = np.full(n, math.inf)
    np.divide(effort, kp, out=bound, where=kp > 0)
    targets = np.clip(smoothed.astype(np.float64), np.asarray(q) - bound, np.asarray(q) + bound)
    feedforward = np.zeros(n)
    targets[ankles] = np.asarray(q)[ankles]
    feedforward[ankles] = (smoothed[ankles].astype(np.float64) - np.asarray(q)[ankles]) * kp[ankles]
    torque = kp*(targets - q) - kd*np.asarray(dq) + feedforward
    return {"smoothed": smoothed, "targets": targets, "kp": kp, "kd": kd,
            "feedforward": feedforward, "torque": torque}


class RecoveryReference:
    def __init__(self, profile, inference):
        import numpy as np
        self.profile, self.inference = profile, inference
        self.action = np.zeros(profile["dofs"], dtype=np.float32)
        self.countdown = self.steps = self.inferences = 0
        self.time = 0
        self.direction = 0
        self.smoothed = None
        self.last_observation = None

    def start(self, q, quaternion):
        import numpy as np
        self.direction = int(gravity(quaternion)[0] < 0)
        self.variant = self.profile["variants"]["faceup" if self.direction else "facedown"]
        self.smoothed = np.asarray(q, dtype=np.float32).copy()
        self.action = np.zeros(self.profile["dofs"], dtype=np.float32)
        self.countdown = self.steps = self.inferences = 0
        self.time = 0

    def substep(self, q, dq, quaternion, gyro):
        import numpy as np
        profile = self.profile
        self.time = self.inferences * profile["control_dt"]
        frame = min(max(math.floor((self.time - 1)/profile["control_dt"]), 0), len(self.variant["joint"]) - 1)
        joint = self.variant["joint"][frame]
        if self.countdown == 0:
            phase = min(self.time / (len(self.variant["joint"])*profile["control_dt"] + 1), 1)
            self.last_observation = observation(
                profile, self.direction, phase, joint, self.variant["grav"][frame],
                self.variant["height"][frame][0], q, dq, quaternion, gyro, self.action)
            self.action = np.clip(self.inference(self.last_observation), -1, 1).astype(np.float32)
            self.action[profile["zero_action_indices"]] = 0
            self.inferences += 1
            self.countdown = round(profile["control_dt"]/profile["physics_dt"])
            self.time = self.inferences * profile["control_dt"]
            frame = min(max(math.floor((self.time - 1)/profile["control_dt"]), 0), len(self.variant["joint"]) - 1)
            joint = self.variant["joint"][frame]
        result = command(profile, self.direction, self.time, joint, self.action, self.smoothed, q, dq)
        self.smoothed = result["smoothed"]
        self.countdown -= 1
        self.steps += 1
        return result
