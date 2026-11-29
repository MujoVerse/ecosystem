"""State for cyclic joint policies, shared by walking and an optional ball model.

The pack owns joint order, offsets, limits, cadence, phase parameters and the
ball model's entry/exit envelope. All distances and velocities are SI units.
"""
import math


class PhaseState:
    def __init__(self, spec):
        import numpy as np
        self.spec = spec
        self.config = spec["observation"]["phase"]
        self.indices = [spec["joints"].index(j) for j in spec["action"]["joints"]]
        self.offset = np.broadcast_to(np.asarray(spec["action"].get("offset", 0), dtype=np.float32), (len(self.indices),)).copy()
        self.limits = np.asarray(self.config["joint_limits"], dtype=np.float32)
        self.phase = np.float32(0)
        self.raw_frequency = np.float32(self.config["base_frequency"])
        self.frequency = self.raw_frequency
        self.filtered_velocity = np.zeros(len(spec["joints"]), dtype=np.float32)
        self.previous_q = None
        self.history = None
        self.old_ball = np.zeros(2, dtype=np.float32)
        self.walking = False
        self.slow_time = float(self.config["stop_delay"])
        self.kicking = False
        self.last_ball_distance = 0.

    def observe(self, q, dq):
        """Called at every native 2 ms boundary, including inactive skill time."""
        import numpy as np
        q = np.asarray(q, dtype=np.float32)
        velocity = (np.asarray(dq, dtype=np.float32) if self.previous_q is None else
                    (q - self.previous_q) * np.float32(500))
        limit = np.float32(self.config["velocity_change_limit"])
        self.filtered_velocity += np.clip(velocity - self.filtered_velocity,
                                         np.minimum(-limit, -self.filtered_velocity),
                                         np.maximum(limit, -self.filtered_velocity))
        self.previous_q = q.copy()

    def advance(self, dt=.002):
        import numpy as np
        self.slow_time += dt
        if self.walking:
            self.phase = np.float32(np.fmod(self.phase + np.float32(dt) * self.frequency, np.float32(1)))

    def build(self, state, targets, command, ball=None):
        """Return (selected model descriptor, float32 observation).

        ball contains sole-centred XY, world ball velocity in torso-yaw axes,
        relative heading, requested speed and visibility. Its age is checked by
        the caller; absent/stale observations select walking at the next inference.
        """
        import numpy as np
        from .policy import inverse_rotate
        root = np.asarray(state["root"], dtype=np.float32)
        q = np.asarray(state["q"], dtype=np.float32)
        imu = np.asarray(self.spec["observation"].get("imu", {}).get("quaternion", [1, 0, 0, 0]), dtype=np.float32)
        gravity = inverse_rotate(imu, inverse_rotate(root[3:7], np.array([0, 0, -1], dtype=np.float32)))
        gyro = inverse_rotate(imu, root[10:13])
        position = np.clip(q[self.indices], self.limits[:, 0], self.limits[:, 1]) - self.offset
        last = np.asarray(targets, dtype=np.float32)[self.indices] - self.offset
        frame = np.concatenate((gravity, gyro, position, last, np.zeros(2, dtype=np.float32)))
        length = self.config["history"]
        if self.history is None:
            self.history = np.tile(frame, (length, 1))
            self.history[:-1, 3:6] = 0
        else:
            self.history[:-1] = self.history[1:]
            self.history[-1] = frame

        cmd = np.asarray(command, dtype=np.float32).copy()
        requested = ball is not None and bool(ball.get("requested", True))
        visible = ball is not None and bool(ball.get("visible", False))
        if requested or any(abs(float(v)) >= limit for v, limit in zip(cmd, self.config["slow_command"])):
            self.slow_time = 0
        moving = bool(np.any(cmd != 0)) or requested or self.slow_time < self.config["stop_delay"]
        if moving and not self.walking:
            left = cmd[1] > 0 if cmd[1] != 0 else (cmd[2] > 0 if cmd[2] != 0 else state.get("sole_height_difference", 0) > 0)
            self.phase = np.float32(0 if left else .5)
        self.walking = moving
        if not moving:
            self.phase = np.float32(0)
        elif not np.any(cmd) and not requested:
            cmd[0] = np.float32(self.config["stop_forward"])
        angle = np.float32(np.float32(2) * np.float32(math.pi) * self.phase)
        cycle = np.asarray([math.cos(float(angle)), math.sin(float(angle))], dtype=np.float32) if moving else np.zeros(2, dtype=np.float32)

        skill = self.spec.get("ball_skill")
        xy = np.array(ball["position"] if ball is not None else [0, 0], dtype=np.float32, copy=True)
        distance = float(np.linalg.norm(xy))
        if skill:
            entry = skill["entry"]
            threshold = entry["distance"] + (entry["hysteresis"] if self.last_ball_distance < entry["distance"] else -entry["hysteresis"])
            self.kicking = requested and visible and moving and distance <= threshold
            self.last_ball_distance = distance + (-entry["hysteresis"] if self.kicking else entry["hysteresis"])
        else:
            self.kicking = False
        radius = self.config["ball_position_limit"]
        if distance > radius:
            xy *= np.float32(radius / distance)
        if np.linalg.norm(xy - self.old_ball) > self.config["old_ball_reset_distance"]:
            self.old_ball = xy.copy()
        velocity = self.filtered_velocity[self.indices] * np.float32(self.config["velocity_scale"])
        if self.kicking:
            obs = skill["observation"]
            pi = np.float32(math.pi)
            heading = np.float32(ball["heading"])
            if heading < -pi or heading >= pi:
                heading = np.float32(heading - np.floor(np.float32((heading + pi) / np.float32(2 * pi))) * np.float32(2 * pi))
            ball_velocity = np.array(ball["velocity"], dtype=np.float32, copy=True)
            speed_norm = float(np.linalg.norm(ball_velocity))
            if speed_norm > obs["velocity_limit"]:
                ball_velocity *= np.float32(obs["velocity_limit"] / speed_norm)
            speed = np.float32(np.clip(ball["speed"], *skill["speed"]))
            observation = np.concatenate((gravity, gyro, xy * np.float32(obs["position_scale"]),
                [np.float32(heading / np.float32(math.pi))], cycle, position, velocity, last,
                [self.raw_frequency], np.asarray(obs["flags"], dtype=np.float32),
                ball_velocity * np.float32(obs["velocity_scale"]), [np.float32(0)],
                [np.float32(math.sin(float(heading))), np.float32(math.cos(float(heading)))],
                [np.float32(speed * np.float32(obs["speed_scale"]))], self.old_ball * np.float32(obs["position_scale"])))
            model = skill["model"]
            if "clip" in obs:
                observation = np.clip(observation, *obs["clip"])
        else:
            observation = np.concatenate((self.history.reshape(-1), cmd if moving else np.zeros(3, dtype=np.float32),
                                          cycle, velocity, [self.raw_frequency], np.zeros(6, dtype=np.float32)))
            model = self.spec["models"][0]
            if "clip" in self.spec["observation"]:
                observation = np.clip(observation, *self.spec["observation"]["clip"])
        self.old_ball = xy.copy()
        return model, observation.astype(np.float32)

    def apply(self, raw, targets):
        import numpy as np
        raw = np.asarray(raw, dtype=np.float32).reshape(-1)
        if len(raw) != len(self.indices) + 1 or not np.isfinite(raw).all():
            raise ValueError("cyclic policy: non-finite or wrong-sized action")
        action = self.spec["ball_skill"]["action"] if self.kicking else self.spec["action"]
        result = np.asarray(self.spec["default"]["joint_pos"], dtype=np.float32).copy()
        clipped = np.clip(raw[:-1], *action.get("clip", [-np.inf, np.inf]))
        scaled = (clipped + np.asarray(action.get("bias", 0), dtype=np.float32)) * np.asarray(action.get("scale", 1), dtype=np.float32)
        result[self.indices] = scaled + np.asarray(action.get("offset", 0), dtype=np.float32)
        prior = np.asarray(targets, dtype=np.float32)
        result = prior + np.float32(action.get("filter", 1)) * (result - prior)
        self.raw_frequency = np.float32(np.clip(raw[-1], *self.config["frequency_clip"]))
        self.frequency = np.float32(np.float32(self.config["base_frequency"]) + self.raw_frequency)
        return raw.copy(), result

    def checkpoint(self):
        """JSON-compatible values; model sessions and assets remain outside state."""
        return {key: value.tolist() if hasattr(value, "tolist") else value for key, value in vars(self).items()
                if key not in ("spec", "config", "indices", "offset", "limits")}

    def restore(self, values):
        import numpy as np
        for key in ("phase", "raw_frequency", "frequency"):
            setattr(self, key, np.float32(values[key]))
        for key in ("filtered_velocity", "previous_q", "history", "old_ball"):
            value = values.get(key)
            setattr(self, key, None if value is None else np.asarray(value, dtype=np.float32))
        for key in ("walking", "slow_time", "kicking", "last_ball_distance"):
            setattr(self, key, values[key])


def rollout(policy, seconds, command, settle, reference_physics, viewer):
    """Use the same native state conventions as the ordinary policy runner."""
    np, mj = policy.np, policy.mj
    if not reference_physics:
        policy.shared_physics()
    state = PhaseState(policy.spec)
    targets = np.asarray(policy.spec["default"]["joint_pos"], dtype=np.float32)
    last = np.zeros(len(policy.spec["action"]["joints"])+1, dtype=np.float32)
    config = policy.spec["actuation"]
    kp, kd, effort = [np.asarray(config[k], dtype=np.float32) for k in ("kp", "kd", "effort")]
    soles = policy.spec["observation"]["phase"]["soles"]
    feet = [policy.model.body(s["body"]).id for s in soles]
    offsets = [np.asarray(s["offset"]) for s in soles]
    frames, minimum, start, yaw_sum = [], 1., None, 0.
    countdown = round(policy.spec["control_dt"]/.002)-1 if policy.spec.get("initial_inference") == "last_substep" else 0
    display = None
    if viewer:
        import mujoco.viewer
        display = mujoco.viewer.launch_passive(policy.model, policy.data)
    try:
        for step in range(round((seconds+settle)/.002)):
            sample = policy.state()
            controlled = step*.002 >= settle
            cmd = np.asarray(command if controlled else [0, 0, 0], dtype=np.float32)
            points = [policy.data.xpos[b]+policy.data.xmat[b].reshape(3, 3)@v for b, v in zip(feet, offsets)]
            sample["sole_height_difference"] = float(points[0][2]-points[1][2])
            state.observe(sample["q"], sample["dq"])
            if countdown == 0:
                checkpoint = state.checkpoint()
                checkpoint["prior_targets"] = targets.tolist()
                network, observation = state.build(sample, targets, cmd)
                prior = last.copy()
                last, targets = state.apply(policy.infer(observation, network), targets)
                frames.append(dict(**sample, native_step=step, last_action=prior, command=cmd.copy(),
                    observation=observation, action=last.copy(), targets=targets.copy(), phase=checkpoint,
                    ball=np.zeros(8), ball_model=False))
                countdown = round(policy.spec["control_dt"]/.002)
            countdown -= 1
            policy.data.ctrl[policy.actuators] = np.clip(kp*(targets-sample["q"].astype(np.float32))-kd*sample["dq"].astype(np.float32), -effort, effort)
            state.advance()
            if controlled and start is None:
                start = sample["root"][:3].copy()
            mj.mj_step(policy.model, policy.data)
            mj.mj_forward(policy.model, policy.data)
            root = policy.state()["root"]
            minimum = min(minimum, float(1-2*(root[4]**2+root[5]**2)))
            if controlled:
                yaw_sum += float(root[12])*.002
            if display:
                display.sync()
    finally:
        if display:
            display.close()
    delta = policy.state()["root"][:3]-start
    return frames, dict(robot=policy.spec["id"], seconds=seconds, command=list(command), physics_dt=.002,
        control_dt=policy.spec["control_dt"], mean_forward_speed=float(delta[0]/seconds),
        mean_lateral_speed=float(delta[1]/seconds), mean_yaw_rate=yaw_sum/seconds,
        minimum_upright_cosine=minimum, frames=len(frames), no_fall=minimum>.9)


def check(policy, frames, *, tolerance=1e-5, java=False):
    """Rebuild inference tensors from each recorded cyclic checkpoint.

    The separate native-state replay gate verifies 2 ms velocity/phase evolution;
    this check also works on isolated GameTest inference-boundary recordings.
    """
    from .packs import require
    np = policy.np
    errors = dict(observation=0., action=0., targets=0.)
    counts = dict(walk=0, kick=0)
    mode_errors = 0
    for frame in frames:
        require(isinstance(frame.get("phase"), dict), "policy", "cyclic parity needs recorded phase checkpoints")
        state = PhaseState(policy.spec)
        state.restore(frame["phase"])
        sensors = {key: np.asarray(frame[key]) for key in ("root", "q", "dq")}
        sensors["sole_height_difference"] = frame.get("sole_height_difference", 0)
        values = frame.get("ball")
        ball = None if values is None else dict(position=values[:2], velocity=values[2:4], heading=values[4],
            speed=values[5], visible=bool(values[6]), requested=bool(values[7]))
        prior = np.asarray(frame["phase"]["prior_targets"])
        network, observation = state.build(sensors, prior, frame["command"], ball)
        raw, targets = state.apply(policy.infer(observation, network), prior)
        counts["kick" if state.kicking else "walk"] += 1
        mode_errors += bool(frame.get("ball_model", state.kicking)) != state.kicking
        for key, value in (("observation", observation), ("action", raw), ("targets", targets)):
            expected = np.asarray(frame[key])
            require(value.shape == expected.shape and np.isfinite(value).all() and np.isfinite(expected).all(), "policy", "finite equal-shaped cyclic vectors")
            errors[key] = max(errors[key], float(np.max(np.abs(value-expected), initial=0)))
    passed = len(frames)>=200 and mode_errors==0 and max(errors.values())<=tolerance
    return dict(robot=policy.spec["id"], recorded_states=len(frames), pipeline_states=counts, tolerance=tolerance,
        max_abs_error=errors, model_selection_errors=mode_errors, checkpoint_replay=True, java=bool(java), passed=passed)
