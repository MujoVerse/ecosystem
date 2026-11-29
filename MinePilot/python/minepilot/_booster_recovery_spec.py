"""Standard-library validation for the optional serial Booster recovery contract."""

import hashlib
import math
import struct

from .packs import relative, require


def declaration(spec):
    data = spec["recovery"]
    require(isinstance(data, dict) and data.get("kind") == "booster-serial-fdr-v1"
            and spec["id"] in ("booster_k1", "booster_t1")
            and spec["actuation"]["type"] == "pd", "policy", "recovery kind/robot/actuation")
    relative(data["profile"])
    value = data.get("sha256", "")
    require(isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value),
            "policy", "recovery profile hash")


def validate(profile, joints, network):
    from ._policy_spec import vector
    n = len(joints)
    require(profile.get("format") == "mujobots-booster-recovery" and profile.get("version") == 1
            and (profile.get("robot"), profile.get("dofs")) in (("K1", 22), ("T1", 23))
            and profile["dofs"] == n and profile.get("joints") == joints,
            "policy", "recovery serial joint order/robot")
    require(profile.get("observation_width") == 12 + 4*n and profile.get("control_dt") == .02
            and profile.get("physics_dt") == .002, "policy", "recovery shape/cadence")
    for key in ("reference", "kd", "effort", "q_min", "q_max"):
        vector(profile[key], n, "recovery " + key)
    for i in range(n):
        require(profile["q_min"][i] <= profile["q_max"][i] and profile["kd"][i] >= 0
                and profile["effort"][i] > 0, "policy", "recovery limits/gains")
    require(len(profile["kp"]) == 2, "policy", "recovery kp rows")
    for row in profile["kp"]:
        require(all(v >= 0 for v in vector(row, n, "recovery kp")), "policy", "recovery kp")
    require(0 <= profile["smoothing"] < 1 and profile["prepare_seconds"] == (1 if n == 22 else .9)
            and profile["velocity_scale"] == .1 and math.isfinite(profile["prepare_velocity_limit"])
            and profile["prepare_velocity_limit"] > 0, "policy", "recovery command constants")
    zero = profile["zero_action_indices"]
    require(isinstance(zero, list) and all(type(i) is int and 0 <= i < n for i in zero)
            and len(set(zero)) == len(zero), "policy", "recovery zero indices")
    for direction, name in enumerate(("facedown", "faceup")):
        variant = profile["variants"][name]
        frames = len(variant["joint"])
        require(variant["direction"] == direction and 1 < frames <= 1000, "policy", "recovery frames/direction")
        for key, width in (("joint", n), ("grav", 3), ("height", 1)):
            require(len(variant[key]) == frames, "policy", "recovery reference rows")
            for row in variant[key]:
                vector(row, width, "recovery " + key)
        require(all(row[0] > 0 for row in variant["height"])
                and all(abs(sum(v*v for v in row)-1) < .01 for row in variant["grav"]),
                "policy", "recovery reference gravity/height")
    require(hashlib.sha256(network).hexdigest() == profile["exported_network_sha256"], "policy", "recovery network hash")
    width = 12 + 4*n
    require(len(network) >= 24 and struct.unpack_from("<5If", network) == (0x31564D52, 2, width, n, 5, 0),
            "policy", "recovery network header")
    offset = 24
    for i in range(2*width):
        require(struct.unpack_from("<f", network, offset)[0] == (0 if i < width else 1),
                "policy", "recovery identity normalizer")
        offset += 4
    previous = width
    for _ in range(5):
        columns, rows = struct.unpack_from("<2I", network, offset)
        offset += 8
        size = rows*(columns+1)
        require(columns == previous and 0 < rows <= 2048 and offset+size*4 <= len(network),
                "policy", "recovery layer shape")
        require(all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", network[offset:offset+size*4])),
                "policy", "recovery finite weights")
        offset += size*4
        previous = rows
    require(previous == n and offset == len(network), "policy", "recovery output/trailing data")


def validate_pack(files, prefix, spec):
    declaration(spec)
    path = relative(spec["recovery"]["profile"])
    require(hashlib.sha256(files.read(prefix+path)).hexdigest() == spec["recovery"]["sha256"],
            "policy", "recovery profile hash")
    profile = files.json(prefix+path)
    require(spec["id"] == "booster_"+profile["robot"].lower(), "policy", "recovery identity")
    parent = path.rpartition("/")[0]
    network = prefix + (parent+"/" if parent else "") + relative(profile["network"])
    validate(profile, spec["joints"], files.read(network))
