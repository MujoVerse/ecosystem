"""Python side of the builtin controller kinds: data validation, never inference.

Joint names, counts and profile field mappings come from each pack's robot.json.
Network formats and kind-specific execution contracts remain here.
"""
import math
import re
import struct


def validate(files, entry, robot):
    from .packs import ASSETS, relative, require

    if entry["kind"] not in ("builtin:t2", "builtin:g1"):
        return  # Other kinds are validated by their owning runtime implementation.
    t2 = entry["kind"] == "builtin:t2"
    capabilities = robot["capabilities"]
    require(not capabilities["dribble"] if t2 else not capabilities["recovery"]
            and not any(capabilities.get("head", [0] * 4)), "schema",
            "controller contradicts declared dribble/recovery/head capability")
    prefix = ASSETS + entry["root"]
    parameters = robot["parameters"]

    def parameter(key):
        require(isinstance(parameters.get(key), str), "schema", f"missing parameter {key}")
        return relative(parameters[key])

    def required(name):
        data = files.read(prefix + relative(name))
        require(data, "schema", f"controller empty required file {name}")
        return data

    manifest = files.json(prefix + parameter("manifest"))
    profile = files.json(prefix + relative(robot["joints"]["profile"]))
    require(isinstance(manifest.get("sourceModelSha256"), str)
            and re.fullmatch(r"[a-f0-9]{64}", manifest["sourceModelSha256"]), "schema", "controller source model digest")
    require(isinstance(manifest.get("modelFiles"), list) and robot["mjcf"] in manifest["modelFiles"], "schema", "controller modelFiles")
    for name in manifest["modelFiles"]:
        required(name)
    joint_data = robot["joints"]

    def field(key):
        require(isinstance(joint_data.get(key), str), "schema", f"missing joint field {key}")
        return joint_data[key]

    joints, bodies = field("names"), field("bodies")
    for key in (joints, bodies):
        require(isinstance(profile.get(key), list) and profile[key] and all(isinstance(v, str) for v in profile[key]), "schema", f"controller invalid {key}")
    count = len(profile[joints])
    for key in (field(name) for name in (("defaults", "kp", "kd") if t2 else ("defaults", "kp", "kd", "actionScale"))):
        require(isinstance(profile.get(key), list) and len(profile[key]) == count
                and all(type(v) in (int, float) and math.isfinite(v) for v in profile[key]), "schema", f"controller invalid {key}")
    indices = profile.get(field("policyIndices"))
    require(isinstance(indices, list) and indices, "schema", "controller policy indices")
    for key in (field(name) for name in (("policyIndices",) if t2 else ("policyIndices", "inversePolicyIndices"))):
        length = len(indices) if t2 else count
        require(isinstance(profile.get(key), list) and len(profile[key]) == length
                and all(type(v) is int and 0 <= v < count for v in profile[key])
                and len(set(profile[key])) == length, "schema", f"controller invalid {key}")
    if t2:
        def network(name, inputs, outputs):
            data = required(name)
            require(len(data) >= 20, "schema", "controller policy header")
            magic, version, n, out, layers = struct.unpack_from("<5I", data)
            require(magic == 0x31564d52 and version in (1, 2) and n == inputs and out == outputs
                    and 0 < layers <= len(data) // 8, "schema", "controller policy shape")
            offset = 20 + (4 if version == 2 else 0) + inputs * 8
            previous = inputs
            for _ in range(layers):
                width, height = struct.unpack_from("<II", data, offset)
                require(width == previous and height > 0, "schema", "controller policy layer shape")
                offset += 8 + (width * height + height) * 4
                require(offset <= len(data), "schema", "controller truncated policy")
                previous = height
            require(previous == outputs and offset == len(data), "schema", "controller policy trailing bytes/output shape")
        network(parameter("walk"), 800, len(indices))
        for name in ("supine", "prone"):
            network(parameter(name), 164, count)
        recovery = files.json(prefix + parameter("recoveryProfile"))
        require(all(isinstance(recovery.get(k), list) for k in ("URDF_TO_LAB", "LAB_TO_URDF", "PRONE_ZERO_WAYPOINT_JOINTS"))
                and all(k in recovery.get("variants", {}) for k in ("supine", "prone")), "schema", "controller recovery profile")
    else:
        require(type(profile.get("rootHeight")) in (int, float) and math.isfinite(profile["rootHeight"])
                and profile["rootHeight"] > 0, "schema", "controller rootHeight")
        required(parameter("encoder"))
        required(parameter("decoder"))
        motions = files.json(prefix + parameter("motions"))
        require("stand" in motions and "walk" in motions, "schema", "controller stand/walk references")
        walk = capabilities["walk"]
        require((walk[0] == 0 or "backward" in motions)
                and (walk[2] == 0 or "left" in motions and "right" in motions)
                and (not capabilities["dribble"] or "dribble" in motions),
                "schema", "controller capability envelope needs matching references")
        for motion in motions.values():
            required(motion["resource"])
    visuals = files.json(prefix + relative(robot["visual"]["file"]))
    require(isinstance(visuals.get("meshes"), list) and visuals["meshes"], "schema", "controller visual meshes")
    for mesh in visuals["meshes"]:
        resource = relative(mesh["resource"])
        files.read(resource) if resource.startswith(ASSETS) else required(resource)
