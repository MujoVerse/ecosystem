"""Policy format 1 structural checks. Standard library only; never inference."""
import math

from .packs import relative, require

TERMS = {
    "base_ang_vel", "gyro", "projected_gravity", "joint_pos_rel", "joint_vel",
    "last_action", "command", "base_lin_vel", "local_linvel",
}


def vector(value, count, label):
    values = value if isinstance(value, list) else [value] * count
    require(len(values) == count and all(type(v) in (int, float) and math.isfinite(v) for v in values),
            "policy", f"invalid {label}")
    return values


def history(value):
    require(isinstance(value, dict) and type(value.get("length", 1)) is int
            and value.get("length", 1) >= 1 and value.get("init", "zeros") in ("zeros", "repeat"),
            "policy", "history requires a positive length and zeros/repeat initialization")


def validate_spec(spec):
    require(spec.get("format") == "mujobots-policy" and spec.get("version") == 1
            and spec.get("kind") == "policy", "policy", "unsupported format/version/kind")
    relative(spec["mjcf"])
    for key in ("joints", "bodies"):
        values = spec.get(key)
        require(isinstance(values, list) and values and all(isinstance(v, str) and v for v in values)
                and len(set(values)) == len(values), "policy", f"invalid ordered {key}")
    joints, count = spec["joints"], len(spec["joints"])
    require(spec.get("root_body") in spec["bodies"], "policy", "root_body missing from bodies")
    require(type(spec.get("mass")) in (int, float) and math.isfinite(spec["mass"]) and spec["mass"] > 0,
            "policy", "positive MJCF body mass for physical interaction")
    if "view" in spec:
        require(spec["view"].get("body") in spec["bodies"], "policy", "unknown view body")
        vector(spec["view"]["offset"], 3, "view offset")
    require(all(name in spec["bodies"] for name in spec.get("feet", [])), "policy", "unknown foot body")
    default = spec["default"]
    vector(default["joint_pos"], count, "default pose")
    root_pose = vector(default["root_pose"], 7, "default root pose")
    require(isinstance(default.get("keyframe"), str), "policy", "default keyframe")
    require(root_pose[2] > 0 and abs(sum(v * v for v in root_pose[3:]) - 1) <= 1e-6, "policy", "root pose")
    dt = spec["control_dt"]
    require(type(dt) in (int, float) and math.isfinite(dt) and dt >= .002
            and abs(dt / .002 - round(dt / .002)) < 1e-9, "policy", "control_dt must be a multiple of 2 ms")
    require(spec.get("initial_inference", "immediate") in ("immediate", "last_substep"), "policy", "initial inference")
    obs = spec["observation"]
    require(obs.get("state_dtype", "float64") in ("float32", "float64"), "policy", "state dtype")
    history(obs.get("history", {}))
    width = 0
    for term in obs.get("terms", []):
        require(term.get("term") in TERMS, "policy", f"unregistered observation term {term.get('term')}")
        require("joints" not in term or term["term"] in ("joint_pos_rel", "joint_vel"),
                "policy", "joint selector only applies to joint terms")
        selected = term.get("joints", joints)
        require(isinstance(selected, list) and selected and all(j in joints for j in selected)
                and len(set(selected)) == len(selected), "policy", "observation joints")
        n = len(selected) if term["term"] in ("joint_pos_rel", "joint_vel") else (
            len(spec["action"]["joints"]) if term["term"] == "last_action" else 3)
        vector(term.get("scale", 1), n, "observation scale")
        if "clip" in term:
            bounds = vector(term["clip"], 2, "observation clip")
            require(bounds[0] <= bounds[1], "policy", "ordered observation clip")
        history(term.get("history", {}))
        width += n * term.get("history", {}).get("length", 1)
    width *= obs.get("history", {}).get("length", 1)
    if obs.get("layout") == "cyclic_history":
        from ._phase_spec import validate_phase
        width = validate_phase(spec)
    else:
        require(obs.get("layout", "terms") == "terms" and "ball_skill" not in spec,
                "policy", "unknown observation layout or ball skill without a cyclic walking contract")
        require(obs.get("terms") and not spec["action"].get("frequency", False),
                "policy", "term observations require terms and joint-only actions")
    if "clip" in obs:
        bounds = vector(obs["clip"], 2, "observation clip")
        require(bounds[0] <= bounds[1], "policy", "ordered observation clip")
    imu = obs.get("imu", {})
    vector(imu.get("position", [0, 0, 0]), 3, "IMU position")
    require(imu.get("body", spec["root_body"]) == spec["root_body"], "policy", "B1 IMU must be fixed on root body")
    vector(imu.get("quaternion", [1, 0, 0, 0]), 4, "IMU quaternion")
    require(abs(sum(v * v for v in imu.get("quaternion", [1, 0, 0, 0])) - 1) <= 1e-6, "policy", "IMU quaternion")
    action = spec["action"]
    require(isinstance(action["joints"], list) and action["joints"]
            and len(set(action["joints"])) == len(action["joints"])
            and all(j in joints for j in action["joints"]), "policy", "action joints")
    for key, default_value in (("scale", 1), ("offset", 0), ("bias", 0)):
        vector(action.get(key, default_value), len(action["joints"]), f"action {key}")
    if "clip" in action:
        bounds = vector(action["clip"], 2, "action clip")
        require(bounds[0] <= bounds[1], "policy", "ordered action clip")
    require(0 < action.get("filter", 1) <= 1, "policy", "action filter")
    require(action.get("dtype", "float64") in ("float32", "float64"), "policy", "action dtype")
    actuation = spec["actuation"]
    require(actuation["type"] in ("position", "pd"), "policy", "actuation type")
    require(len(actuation["actuators"]) == count and len(set(actuation["actuators"])) == count,
            "policy", "one actuator per ordered joint")
    if actuation["type"] == "pd":
        for key in ("kp", "kd", "effort"):
            values = vector(actuation[key], count, key)
            require(all(v >= 0 for v in values), "policy", f"negative {key}")
    commands = spec["commands"]
    require([c["name"] for c in commands] == ["vx", "vy", "yaw"], "policy", "ordered command names vx,vy,yaw")
    for command in commands:
        limits = vector(command["limits"], 2, "command limits")
        require(limits[0] <= 0 <= limits[1], "policy", "command envelope must contain zero")
    for command in commands[1:]:
        require(command["limits"][0] == -command["limits"][1], "policy", "semantic lateral/yaw limits are symmetric")
    models = spec["models"]
    require(isinstance(models, list) and len(models) == 1, "policy", "B1 requires one model")
    model = models[0]
    relative(model["file"])
    require(all(isinstance(model.get(k), str) and model[k] for k in ("input", "output")), "policy", "model tensor names")
    require(model["input_shape"] in ([width], [1, width]), "policy", "model input shape vs observation width")
    require(all(type(v) is int and v > 0 for v in model["input_shape"]), "policy", "integer model input shape")
    for key in ("input_dtype", "output_dtype"):
        require(model.get(key, "float32") == "float32", "policy", f"model {key} must be float32")
    from ._phase_spec import output_width
    output_shape = ([1] if len(model["input_shape"]) == 2 else []) + [output_width(spec)]
    require(model.get("output_shape", output_shape) == output_shape, "policy", "model output shape")
    require(isinstance(spec.get("model_files"), list) and spec["mjcf"] in spec["model_files"],
            "policy", "model_files must include MJCF")
    for name in spec["model_files"]:
        relative(name)
    if "recovery" in spec:
        from ._booster_recovery_spec import declaration
        declaration(spec)
    return width


def validate_pack(files, entry, robot):
    from .packs import ASSETS
    prefix = ASSETS + entry["root"]
    if "motion" in robot:
        from ._motion_profiles import validate_profiles
        validate_profiles(files, entry, robot)
    path = relative(robot["policy"])
    spec = files.json(prefix + path)
    validate_spec(spec)
    if "sole_frames" in robot:
        require(isinstance(robot["sole_frames"], list) and len(robot["sole_frames"]) == 2,
                "motion", "two named sole frames")
        for sole in robot["sole_frames"]:
            require(sole["body"] in spec["bodies"], "motion", "unknown sole body")
            vector(sole["offset"], 3, "sole offset")
    require(spec["id"] == entry["id"] and spec["mjcf"] == robot["mjcf"], "policy", "robot/policy identity or MJCF mismatch")
    require(robot["joints"] == {"profile": path, "names": "joints"}, "policy", "joint profile must select policy.json joints")
    for name in spec["model_files"] + [m["file"] for m in spec["models"]]:
        require(files.read(prefix + relative(name)), "policy", f"empty file {name}")
    from ._onnx_signature import validate_signature
    validate_signature(files.read(prefix + relative(spec["models"][0]["file"])), spec)
    if "ball_skill" in spec:
        skill = spec["ball_skill"]
        validate_signature(files.read(prefix + relative(skill["model"]["file"])),
                           dict(spec, models=[skill["model"]], action=skill["action"]))
    if spec.get("parity"):
        files.read(prefix + relative(spec["parity"]))
    commands = spec["commands"]
    expected = [*commands[0]["limits"], commands[1]["limits"][1], commands[2]["limits"][1]]
    capabilities = robot["capabilities"]
    speed = spec["ball_skill"]["speed"] if "ball_skill" in spec else [0, 0]
    if "recovery" in spec:
        from ._booster_recovery_spec import validate_pack as validate_recovery
        validate_recovery(files, prefix, spec)
    require(capabilities["walk"] == expected and capabilities["recovery"] == ("recovery" in spec) and not capabilities["dribble"]
            and not any(capabilities.get("head", [0] * 4)) and capabilities.get("shotSpeed", [0, 0]) == speed,
            "policy", "capabilities must match policy walking and ball-skill contracts")
    visuals = files.json(prefix + relative(robot["visual"]["file"]))
    require(visuals.get("meshes") and all(m["body"] in spec["bodies"] for m in visuals["meshes"]),
            "policy", "visual attachments must use declared bodies")
    for mesh in visuals["meshes"]:
        resource = relative(mesh["resource"])
        files.read(resource if resource.startswith(ASSETS) else prefix + resource)
