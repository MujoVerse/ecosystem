"""Data-driven B1 policies. Optional numerical packages are loaded only on use."""
from contextlib import ExitStack
import json
from pathlib import Path
from typing import Any, Callable

from ._policy_spec import validate_spec, vector
from .packs import ASSETS, PackError, open_pack, relative, require


def _dependencies():
    try:
        import numpy as np
        import mujoco
        import onnxruntime as ort
    except ImportError as error:
        raise PackError("policy: install minepilot[policy] (numpy, mujoco and onnxruntime)") from error
    return np, mujoco, ort


def inverse_rotate(quaternion, value):
    """MuJoCo WXYZ, with the input dtype retained for float32 deployment specs."""
    import numpy as np
    xyz = quaternion[1:]
    t = np.cross(xyz, value) * 2
    return value - quaternion[0] * t + np.cross(xyz, t)


class History:
    def __init__(self, config):
        self.length, self.init = config.get("length", 1), config.get("init", "zeros")
        self.values = None

    def append(self, value):
        import numpy as np
        if self.values is None:
            self.values = np.tile(value, (self.length, 1)) if self.init == "repeat" else np.zeros(
                (self.length, value.size), dtype=np.float32)
        else:
            self.values[:-1] = self.values[1:]
        self.values[-1] = value
        return self.values.reshape(-1).copy()


class ObservationBuilder:
    """Registered ordered terms, term-local history then frame-major history."""
    terms: dict[str, Callable[..., Any]] = {}

    @classmethod
    def register(cls, name, function):
        if name in cls.terms:
            raise ValueError(f"Observation term already registered: {name}")
        cls.terms[name] = function

    def __init__(self, spec):
        import numpy as np
        self.spec = spec
        self.config = spec["observation"]
        self.dtype = np.float32 if self.config.get("state_dtype") == "float32" else np.float64
        self.default = np.asarray(vector(spec["default"]["joint_pos"], len(spec["joints"]), "default pose"), dtype=self.dtype)
        self.term_history = [History(term.get("history", {})) for term in self.config["terms"]]
        self.history = History(self.config.get("history", {}))

    def build(self, state, last_action, command):
        import numpy as np
        root = np.asarray(state["root"], dtype=self.dtype)
        imu = self.config.get("imu", {})
        imu_q = np.asarray(imu.get("quaternion", [1, 0, 0, 0]), dtype=self.dtype)
        gyro_root = root[10:13]
        local_velocity = inverse_rotate(root[3:7], root[7:10])
        local_velocity += np.cross(gyro_root, np.asarray(imu.get("position", [0, 0, 0]), dtype=self.dtype))
        context = {
            "base_ang_vel": inverse_rotate(imu_q, gyro_root),
            "projected_gravity": inverse_rotate(imu_q, inverse_rotate(
                root[3:7], np.asarray([0, 0, -1], dtype=self.dtype))),
            "base_lin_vel": inverse_rotate(imu_q, local_velocity),
            "joint_pos_rel": np.asarray(state["q"], dtype=self.dtype) - self.default,
            "joint_vel": np.asarray(state["dq"], dtype=self.dtype),
            "last_action": np.asarray(last_action, dtype=self.dtype),
            "command": np.asarray(command, dtype=self.dtype),
        }
        frames = []
        for term, history in zip(self.config["terms"], self.term_history):
            value = self.terms[term["term"]](context).copy()
            if term["term"] in ("joint_pos_rel", "joint_vel") and "joints" in term:
                value = value[[self.spec["joints"].index(j) for j in term["joints"]]]
            value *= np.asarray(term.get("scale", 1), dtype=self.dtype)
            if "clip" in term:
                value = np.clip(value, *term["clip"])
            frames.append(history.append(value.astype(np.float32)))
        frame = np.concatenate(frames)
        if "clip" in self.config:
            frame = np.clip(frame, *self.config["clip"])
        return self.history.append(frame)


for _name in ("base_ang_vel", "projected_gravity", "base_lin_vel", "joint_pos_rel", "joint_vel", "last_action", "command"):
    ObservationBuilder.register(_name, lambda context, name=_name: context[name])
ObservationBuilder.register("gyro", lambda context: context["base_ang_vel"])
ObservationBuilder.register("local_linvel", lambda context: context["base_lin_vel"])


class ActionTransform:
    def __init__(self, spec):
        import numpy as np
        self.spec, self.config = spec, spec["action"]
        self.dtype = np.float32 if self.config.get("dtype") == "float32" else np.float64
        self.default = np.asarray(vector(spec["default"]["joint_pos"], len(spec["joints"]), "default pose"), dtype=self.dtype)
        self.targets = self.default.copy()
        self.indices = [spec["joints"].index(j) for j in self.config["joints"]]

    def apply(self, raw):
        import numpy as np
        action = np.asarray(raw, dtype=np.float32).reshape(-1).copy()
        require(action.size == len(self.indices) and np.isfinite(action).all(), "policy", "non-finite or wrong-sized model output")
        if "clip" in self.config:
            action = np.clip(action, *self.config["clip"])
        scaled = (action + np.asarray(self.config.get("bias", 0), dtype=np.float32)) * np.asarray(
            self.config.get("scale", 1), dtype=np.float32)
        desired = self.default.copy()
        desired[self.indices] = scaled.astype(self.dtype) + np.asarray(self.config.get("offset", 0), dtype=self.dtype)
        alpha = self.dtype(self.config.get("filter", 1))
        self.targets += alpha * (desired - self.targets)
        return action, self.targets.copy()


class Policy:
    def __init__(self, path, robot_id=None, motion=None):
        self.stack = ExitStack()
        try:
            self.pack = self.stack.enter_context(open_pack(path))
            entries = [r for r in self.pack.manifest["robots"] if r["kind"] == "policy"
                       and (robot_id is None or robot_id == r["id"])]
            require(len(entries) == 1, "policy", "select exactly one policy robot with --robot")
            self.entry = entries[0]
            asset_root = relative(self.entry["root"])
            require(asset_root == f"robots/{self.entry['id']}/", "policy", "robot root must match id")
            self.directory = self.stack.enter_context(self.pack.directory())
            self.root = self.directory / ASSETS / asset_root
            from ._motion_profiles import select
            robot = select(json.loads((self.root / "robot.json").read_text(encoding="utf-8")), motion)
            self.spec = json.loads((self.root / relative(robot["policy"])).read_text(encoding="utf-8"))
            self.width = validate_spec(self.spec)
            require(robot["id"] == self.entry["id"] == self.spec["id"] and robot["kind"] == "policy"
                    and robot["mjcf"] == self.spec["mjcf"], "policy", "robot/policy identity or MJCF mismatch")
            self.np, self.mj, ort = _dependencies()
            self.model = self.mj.MjModel.from_xml_path(str(self.root / self.spec["mjcf"]))
            self.data = self.mj.MjData(self.model)
            self.mj.mj_resetDataKeyframe(self.model, self.data, self.model.key(self.spec["default"]["keyframe"]).id)
            joint_ids = [self.model.joint(j).id for j in self.spec["joints"]]
            self.qadr = self.model.jnt_qposadr[joint_ids]
            self.dadr = self.model.jnt_dofadr[joint_ids]
            self.root_joint = next(j for j in range(self.model.njnt)
                                   if self.model.jnt_type[j] == self.mj.mjtJoint.mjJNT_FREE)
            self.root_qadr = int(self.model.jnt_qposadr[self.root_joint])
            self.root_dadr = int(self.model.jnt_dofadr[self.root_joint])
            require(self.np.allclose(self.data.qpos[self.qadr], self.spec["default"]["joint_pos"], rtol=0, atol=1e-7)
                    and self.np.allclose(self.data.qpos[self.root_qadr:self.root_qadr + 7],
                                        self.spec["default"]["root_pose"], rtol=0, atol=1e-7),
                    "policy", "MJCF keyframe and policy default pose differ")
            self.actuators = [self.model.actuator(a).id for a in self.spec["actuation"]["actuators"]]
            model_spec = self.spec["models"][0]
            from ._onnx_signature import validate_signature
            validate_signature((self.root / model_spec["file"]).read_bytes(), self.spec)
            options = ort.SessionOptions()
            options.intra_op_num_threads = options.inter_op_num_threads = 1
            self.session = ort.InferenceSession(str(self.root / model_spec["file"]), options, providers=["CPUExecutionProvider"])
            from ._phase_spec import output_width
            for tensors, name, shape in (
                (self.session.get_inputs(), model_spec["input"], model_spec["input_shape"]),
                (self.session.get_outputs(), model_spec["output"],
                 ([1] if len(model_spec["input_shape"]) == 2 else []) + [output_width(self.spec)]),
            ):
                require(len(tensors) == 1 and tensors[0].name == name and tensors[0].shape == shape
                        and tensors[0].type == "tensor(float)", "policy", "ONNX names/shapes/dtypes differ from policy.json")
            self.sessions = {model_spec["file"]: self.session}
            self.phase = None
            if self.spec["observation"].get("layout") == "cyclic_history":
                from ._phase_policy import PhaseState
                self.phase = PhaseState(self.spec)
                if "ball_skill" in self.spec:
                    network = self.spec["ball_skill"]["model"]
                    validate_signature((self.root/network["file"]).read_bytes(), dict(self.spec, models=[network]))
                    self.sessions[network["file"]] = ort.InferenceSession(str(self.root/network["file"]), options, providers=["CPUExecutionProvider"])
            self.builder = None if self.phase else ObservationBuilder(self.spec)
            self.transform = None if self.phase else ActionTransform(self.spec)
            self.last_action = self.np.zeros(output_width(self.spec), dtype=self.np.float32)
            self.mj.mj_forward(self.model, self.data)
        except Exception:
            self.stack.close()
            raise

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.stack.close()

    def state(self):
        np = self.np
        return {"root": np.concatenate((self.data.qpos[self.root_qadr:self.root_qadr + 7],
                                       self.data.qvel[self.root_dadr:self.root_dadr + 6])).copy(),
                "q": self.data.qpos[self.qadr].copy(), "dq": self.data.qvel[self.dadr].copy()}

    def set_state(self, state):
        self.data.qpos[self.root_qadr:self.root_qadr + 7] = state["root"][:7]
        self.data.qvel[self.root_dadr:self.root_dadr + 6] = state["root"][7:]
        self.data.qpos[self.qadr], self.data.qvel[self.dadr] = state["q"], state["dq"]
        self.mj.mj_forward(self.model, self.data)

    def infer(self, observation, network=None):
        model = network or self.spec["models"][0]
        return self.sessions[model["file"]].run([model["output"]], {model["input"]: observation.reshape(model["input_shape"])})[0].reshape(-1)

    def shared_physics(self):
        # Match the SceneXml global options, not the child MJCF's ignored option block.
        defaults = self.mj.MjModel.from_xml_string(
            '<mujoco><option timestep="0.002" integrator="implicitfast"/></mujoco>').opt
        for key in ("timestep", "integrator", "solver", "iterations", "ls_iterations",
                    "tolerance", "impratio", "disableflags", "enableflags"):
            setattr(self.model.opt, key, getattr(defaults, key))
        for g in range(self.model.ngeom):
            if self.model.geom_bodyid[g] == 0:
                self.model.geom_friction[g] = [.8, .005, .0001]
                self.model.geom_priority[g] = 0
                self.model.geom_condim[g] = 3
                self.model.geom_contype[g] = 1
                self.model.geom_conaffinity[g] = 2

    def rollout(self, seconds=10, command=(.5, 0, 0), settle=2, reference_physics=False, viewer=False):
        if self.phase is not None:
            from ._phase_policy import rollout
            return rollout(self, seconds, command, settle, reference_physics, viewer)
        np, mj = self.np, self.mj
        if not reference_physics:
            self.shared_physics()
        dt = float(self.model.opt.timestep)
        period = round(self.spec["control_dt"] / dt)
        countdown = period - 1 if self.spec.get("initial_inference") == "last_substep" else 0
        frames, start, yaw_sum, minimum_up = [], None, 0., 1.
        elapsed = 0.
        self.mj.mj_forward(self.model, self.data)
        display = self.stack.enter_context(__import__("mujoco.viewer", fromlist=["launch_passive"]).launch_passive(
            self.model, self.data)) if viewer else None
        while elapsed < seconds + settle - dt / 2:
            state = self.state()
            controlled = elapsed >= settle - dt / 2
            requested = np.asarray(command if controlled else (0, 0, 0), dtype=np.float64)
            if controlled and start is None:
                start = state["root"][:3].copy()
            if countdown == 0:
                before = self.last_action.copy()
                observation = self.builder.build(state, before, requested)
                raw = self.infer(observation)
                self.last_action, targets = self.transform.apply(raw)
                frames.append({**state, "last_action": before, "command": requested.copy(),
                               "observation": observation, "action": self.last_action.copy(),
                               "targets": targets, "time": elapsed})
                countdown = period
            countdown -= 1
            targets = self.transform.targets
            actuation = self.spec["actuation"]
            if actuation["type"] == "pd":
                dtype = np.float32 if self.spec["observation"].get("state_dtype") == "float32" else np.float64
                controls = np.asarray(actuation["kp"], dtype=dtype) * (targets - state["q"].astype(dtype))
                controls -= np.asarray(actuation["kd"], dtype=dtype) * state["dq"].astype(dtype)
                effort = np.asarray(actuation["effort"])
                controls = np.clip(controls, -effort, effort)
            else:
                controls = targets
            self.data.ctrl[self.actuators] = controls
            mj.mj_step(self.model, self.data)
            # The reference control callback consumes current position/velocity-stage sensors.
            mj.mj_forward(self.model, self.data)
            root = self.state()["root"]
            up = 1 - 2 * (root[4] ** 2 + root[5] ** 2)
            minimum_up = min(minimum_up, float(up))
            if controlled:
                yaw_sum += float(root[12]) * dt
            elapsed += dt
            if display:
                display.sync()
        displacement = self.state()["root"][:3] - start
        metrics = {"robot": self.spec["id"], "seconds": seconds, "command": list(command),
                   "physics_dt": dt, "control_dt": self.spec["control_dt"],
                   "mean_forward_speed": float(displacement[0] / seconds),
                   "mean_lateral_speed": float(displacement[1] / seconds),
                   "mean_yaw_rate": yaw_sum / seconds, "minimum_upright_cosine": minimum_up,
                   "frames": len(frames), "no_fall": minimum_up > .9}
        return frames, metrics


def _write_recording(path, frames):
    import numpy as np
    path.parent.mkdir(parents=True, exist_ok=True)
    np.savez_compressed(path, **{key: np.asarray([json.dumps(f[key]) if key == "phase" else f[key] for f in frames]) for key in frames[0]})


def check(policy, frames, *, tolerance=1e-5, java=False):
    if policy.spec["observation"].get("layout") == "cyclic_history":
        from ._phase_policy import check
        return check(policy, frames, tolerance=tolerance, java=java)
    from ._policy_reference import Reference
    np = policy.np
    reference = Reference(policy.spec, policy.model)
    builder, transform = ObservationBuilder(policy.spec), ActionTransform(policy.spec)
    errors = {"observation": 0., "action": 0., "targets": 0.}
    if java:
        errors.update(java_observation=0., java_action=0., java_targets=0.)
    def difference(x, y):
        x, y = np.asarray(x), np.asarray(y)
        require(x.shape == y.shape and np.isfinite(x).all() and np.isfinite(y).all(),
                "policy", "parity vectors require identical shapes and finite elements")
        return float(np.max(np.abs(x - y), initial=0))

    for frame in frames:
        state = {k: np.asarray(frame[k]) for k in ("root", "q", "dq")}
        policy.set_state(state)
        previous, command = np.asarray(frame["last_action"]), np.asarray(frame["command"])
        actual = builder.build(state, previous, command)
        expected = reference.observation(policy.data, previous, command)
        raw, raw_reference = policy.infer(actual), policy.infer(expected)
        action, targets = transform.apply(raw)
        ref_action, ref_targets = reference.targets(raw_reference)
        for name, x, y in (("observation", actual, expected), ("action", action, ref_action), ("targets", targets, ref_targets)):
            errors[name] = max(errors[name], difference(x, y))
        if java:
            for name, value in (("observation", actual), ("action", action), ("targets", targets)):
                errors["java_" + name] = max(errors["java_" + name], difference(value, frame[name]))
    passed = len(frames) >= 200 and all(np.isfinite(v) and v <= tolerance for v in errors.values())
    return {"robot": policy.spec["id"], "recorded_states": len(frames), "tolerance": tolerance,
            "max_abs_error": errors, "passed": passed}


def add_arguments(commands):
    actions = commands.add_parser("policy").add_subparsers(dest="action", required=True)
    for name in ("check", "play"):
        p = actions.add_parser(name)
        p.add_argument("path", type=Path)
        p.add_argument("--robot")
        p.add_argument("--motion", help="Control profile id; physical robot assets remain shared")
        p.add_argument("-o", "--output", type=Path)
        if name == "check":
            p.add_argument("--states", type=Path, help="policy play NPZ or GameTest JSON dump")
            p.add_argument("--recording", type=Path, help="A3 NPZ paired with the GameTest dump")
            p.add_argument("--tolerance", type=float, default=1e-5)
        else:
            p.add_argument("--seconds", type=float, default=10)
            p.add_argument("--settle", type=float, default=2)
            p.add_argument("--vx", type=float, default=.5)
            p.add_argument("--vy", type=float, default=0)
            p.add_argument("--yaw", type=float, default=0)
            p.add_argument("--record", type=Path)
            p.add_argument("--viewer", action="store_true")
            p.add_argument("--reference-physics", action="store_true")


def run_command(args):
    with Policy(args.path, args.robot, getattr(args, "motion", None)) as policy:
        if args.action == "play":
            require(args.seconds > 0 and args.settle >= 0, "policy", "duration")
            command = (args.vx, args.vy, args.yaw)
            for value, spec in zip(command, policy.spec["commands"]):
                require(spec["limits"][0] <= value <= spec["limits"][1], "policy", f"command outside {spec['name']} envelope")
            frames, result = policy.rollout(args.seconds, command, args.settle, args.reference_physics, args.viewer)
            if args.record:
                _write_recording(args.record, frames)
        else:
            require(0 < args.tolerance <= 1e-5, "policy", "parity tolerance must be <=1e-5")
            java = args.states and args.states.suffix == ".json"
            if java:
                document = json.loads(args.states.read_text())
                frames = document["frames"]
            elif args.states:
                with policy.np.load(args.states, allow_pickle=False) as data:
                    frames = [{key: data[key][i] for key in data.files} for i in range(len(data["root"]))]
                    if "phase" in data:
                        for frame in frames:
                            frame["phase"] = json.loads(str(frame["phase"]))
            else:
                frames, _ = policy.rollout()
            result = check(policy, frames, tolerance=args.tolerance, java=java)
            if args.recording:
                require(java, "policy", "--recording needs a GameTest JSON dump")
                with policy.np.load(args.recording, allow_pickle=False) as data:
                    order = [policy.spec["joints"].index(str(j)) for j in data["joint_names"]]
                    by_step = {f["native_step"]: f for f in frames}
                    errors = {name: 0. for name in ("qpos", "qvel", "root_pose", "walk_command", "action")}
                    matches = 0
                    for i, step in enumerate(data["native_step"].reshape(-1)):
                        require(int(step) in by_step, "policy", "A3 frame absent from GameTest dump")
                        frame = by_step[int(step)]
                        anchor = frame["scene_anchor_minecraft"]
                        root = policy.np.asarray(frame["root"][:7]).copy()
                        root[:3] += [anchor[0], -anchor[2], anchor[1]]
                        joint_action = policy.np.zeros(len(policy.spec["joints"]), dtype=policy.np.float32)
                        action = frame["action"]
                        if policy.phase is not None:
                            profile = policy.spec["ball_skill"]["action"] if frame.get("ball_model", False) else policy.spec["action"]
                            action = policy.np.clip(action[:-1], *profile.get("clip", [-float("inf"), float("inf")]))
                        for j, name in enumerate(policy.spec["action"]["joints"]):
                            joint_action[policy.spec["joints"].index(name)] = action[j]
                        values = {"qpos": policy.np.asarray(frame["q"])[order],
                                  "qvel": policy.np.asarray(frame["dq"])[order], "root_pose": root,
                                  "walk_command": policy.np.asarray(frame["command"]), "action": joint_action[order]}
                        for key, actual in values.items():
                            expected = data[key][i]
                            require(expected.shape == actual.shape and policy.np.isfinite(expected).all()
                                    and policy.np.isfinite(actual).all(), "policy", "A3 finite values and exact shapes")
                            errors[key] = max(errors[key], float(policy.np.max(policy.np.abs(expected - actual))))
                        matches += 1
                    result["a3"] = {"frames": matches, "max_abs_error": errors}
                    result["passed"] &= matches >= 200 and max(errors.values()) <= args.tolerance
        if args.output:
            args.output.parent.mkdir(parents=True, exist_ok=True)
            args.output.write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps(result, indent=2))
        return 0 if result.get("passed", True) else 1
