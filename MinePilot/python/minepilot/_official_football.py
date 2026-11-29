"""Static integrity checks for the explicitly adapted local K1 football profile."""

import hashlib
import math
import struct

from .packs import ASSETS, relative, require
from ._motion_profiles import profiles


def validate(files, entry, robot):
    if "official_football" not in robot:
        return None
    require(entry["id"] in ("booster_k1", "booster_t1") and entry["kind"] == "policy", "football", "official robot identity")
    t1 = entry["id"] == "booster_t1"
    official = next((p for p in profiles(robot) if p["id"] == "official"), None)
    require(official is not None and official["football_provider"] == ("booster_official_t1" if t1 else "booster_official_k1"),
            "football", "official profile binding")
    prefix = ASSETS + entry["root"]
    walk = files.json(prefix + official["policy"])
    require(walk.get("gait", {}).get("provider") == "booster-official" and walk["actuation"]["type"] == "pd",
            "football", "official torque WALK contract")
    declaration = robot["official_football"]
    path = relative(declaration["profile"])
    data = files.read(prefix + path)
    require(hashlib.sha256(data).hexdigest() == declaration.get("sha256"), "football", "profile hash")
    profile = files.json(prefix + path)
    if t1:
        validate_t1(files, prefix + path.rpartition("/")[0] + "/", profile, walk)
        require(declaration.get("fancy_kick", False) is (profile["version"] >= 2),
                "football", "T1 fancy declaration matches the loaded contract")
        require(declaration.get("goalkeep", False) is (profile["version"] >= 3),
                "football", "T1 goalie declaration matches the loaded contract")
        require(declaration.get("short_pass", False) is (profile["version"] >= 4),
                "football", "T1 pass declaration matches the loaded contract")
        require(declaration.get("fancy_forward", False) is (profile["version"] >= 5),
                "football", "T1 fancy-forward declaration matches the loaded contract")
        return profile
    require(profile.get("format") == "mujobots-booster-k1-football" and profile.get("version") == 1
            and profile.get("joints") == walk["joints"] and len(walk["joints"]) == 22,
            "football", "profile identity/joints")
    constants = dict(control_dt=.02, physics_dt=.002, history=10, frame_width=71, action_scale=.25,
                     target_filter=.8, velocity_scale=.1, ball_distance_clip=2,
                     clip_observation=100, clip_action=10)
    require(all(profile.get(k) == v for k, v in constants.items()), "football", "profile constants")
    require(profile.get("action_indices") == [2, 6, 10, 16, 3, 7, 11, 17, 4, 8, 12, 18, 5, 9, 13, 19, 14, 20, 15, 21],
            "football", "serial action mapping")
    require(profile.get("default") == [0, 0, .2, -1.25, 0, -.5, .2, 1.25, 0, .5, -.15, 0, 0, .3, -.15, 0, -.15, 0, 0, .3, -.15, 0],
            "football", "serial default pose")
    for key, maximum in (("kp", 100), ("kd", 2), ("effort", 50)):
        values = profile.get(key)
        require(isinstance(values, list) and len(values) == 22
                and all(isinstance(v, (int, float)) and math.isfinite(v) and 0 < v <= maximum for v in values),
                "football", "finite bounded " + key)
    models = profile.get("models", [])
    require(len(models) == 8 and {(m.get("action"), m.get("index")) for m in models}
            == {("shoot", i) for i in range(5)} | {("pass", i) for i in range(3)},
            "football", "eight unique actors")
    parent = prefix + path.rpartition("/")[0] + "/"
    for model in models:
        raw = files.read(parent + relative(model["network"]))
        require(hashlib.sha256(raw).hexdigest() == model["sha256"], "football", "actor hash")
        require(struct.unpack_from("<5If", raw) == (0x31564D52, 2, 710, 20, 4, 0), "football", "network header")
        offset = 24
        require(struct.unpack_from("<1420f", raw, offset) == (0.,)*710 + (1.,)*710, "football", "normalizer")
        offset += 5680
        widths = [710, 512, 256, 128, 20]
        for source, target in zip(widths, widths[1:]):
            require(struct.unpack_from("<2I", raw, offset) == (source, target), "football", "network shape")
            offset += 8
            count = target*(source+1)
            require(all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", raw[offset:offset+count*4])),
                    "football", "finite weights")
            offset += count*4
        require(offset == len(raw), "football", "trailing network bytes")
    return profile


def active_sources(files, entry, robot, motion=None):
    from ._motion_profiles import select
    selected = select(robot, motion)
    if selected["football_provider"] not in ("booster_official_k1", "booster_official_t1"):
        return set()
    profile = validate(files, entry, robot)
    return {("/opt/booster/Gait/" + m["source"], m["source_sha256"])
            for m in profile["models"] if "kind" in m or m["index"] == 0}


def validate_t1(files, parent, profile, walk):
    require(profile.get("format") == "mujobots-booster-t1-football" and profile.get("version") in (1, 2, 3, 4, 5)
            and profile.get("joints") == walk["joints"] and len(walk["joints"]) == 23,
            "football", "T1 identity/joints")
    require(profile.get("pass_adapter") == ("mujoverse-short-pass-blend-0.6-v1" if profile["version"] >= 4 else None),
            "football", "T1 short-pass adapter identity")
    require(profile.get("fancy_forward_adapter") == ("mujoverse-reference-90-v1" if profile["version"] >= 5 else None),
            "football", "T1 fancy-forward adapter identity")
    constants = dict(control_dt=.02, physics_dt=.002, frame_width=76, action_width=21,
                     target_filter=.8, velocity_scale=.1, temporal_dilations=[1, 2, 4], stride=[5, 33, 8],
                     serial_adapter="native_pd_without_firmware_start_stop_hip_lock",
                     kp=[50]*10+[100]*13, kd=[1]*10+[2]*13,
                     effort=[7, 7]+[10]*8+[30, 45, 40, 30, 60, 12, 12, 45, 40, 30, 60, 12, 12],
                     ankles=[15, 16, 21, 22], ankle_kp=50, ankle_kd=1,
                     g_offset_x=[0]*8, g_offset_y=[0, 0, 0, 0, 0, 0, .005, -.01],
                     ball_offset_x=[0]*8, ball_offset_y=[0, 0, 0, 0, 0, 0, .05, 0])
    require(all(profile.get(k) == v for k, v in constants.items()), "football", "T1 constants")
    models = profile.get("models", [])
    kinds = {"forward", "side", "fancy"} if profile["version"] >= 2 else {"forward", "side"}
    if profile["version"] >= 3:
        kinds |= {"goalie_left", "goalie_right"}
    if profile["version"] >= 5:
        kinds.add("fancy_forward")
    require(len(models) == len(kinds) and {m.get("kind") for m in models} == kinds,
            "football", "T1 distinct temporal actors")
    for model in models:
        goalie = model["kind"].startswith("goalie_")
        source = "lib/rma_run_goalie_" + ("lateral" if model["kind"] == "goalie_left" else "lateral2") if goalie else f"lib/T1_vmp_{model['kind']}_kick"
        require(model["source"] == source, "football", "T1 source identity")
        raw = files.read(parent + relative(model["network"]))
        require(hashlib.sha256(raw).hexdigest() == model["sha256"], "football", "T1 model hash")
        header = struct.unpack_from("<6I", raw)
        fancy = model["kind"] == "fancy"
        fancy_forward = model["kind"] == "fancy_forward"
        require(header == ((0x31414D52,1,71,50,13,7) if goalie else
                           (0x314E4354, 2 if fancy else 3 if fancy_forward else 1, 76, 21, 9, 1 if fancy or fancy_forward else 4)), "football", "T1 header")
        offset = 24
        shapes = ((228,64),(192,128),(384,256),(1280,256),(256,128),(268,512),(512,256),(256,128),(128,21)) if fancy else (
            (228,64),(192,128),(384,128),(640,256),(256,64),(208,256),(256,128),(128,128),(128,21))
        if goalie:
            shapes = ((3550,1024),(1024,128),(128,64),(135,256),(256,128),(128,128),(128,13))
        for source, target in shapes:
            require(struct.unpack_from("<2I", raw, offset) == (source, target), "football", "T1 shape")
            offset += 8
            count = target*(source+1)
            require(len(raw[offset:offset+count*4]) == count*4
                    and all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", raw[offset:offset+count*4])),
                    "football", "T1 finite weights")
            offset += count*4
        for _ in range(0 if goalie else header[5]):
            rows, cols = struct.unpack_from("<2I", raw, offset)
            require(180 <= rows <= 400 and cols == 64 and (not fancy or rows == 331)
                    and (not fancy_forward or rows == 291), "football", "T1 reference shape")
            offset += 8
            count = rows*cols
            require(len(raw[offset:offset+count*4]) == count*4
                    and all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", raw[offset:offset+count*4])),
                    "football", "T1 finite embedding")
            offset += count*4
        require(offset == len(raw), "football", "T1 trailing bytes")
