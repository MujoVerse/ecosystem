"""Motion selection changes controller data, never a robot's physical identity."""
import copy
import re

from .packs import relative, require


def profiles(robot):
    if "motion" not in robot:
        return [{"id": "default", "policy": robot.get("policy", "policy.json"), "football_provider": "default"}]
    require(robot["kind"] == "policy", "motion", "profiles require the policy kind")
    motion = robot["motion"]
    require(isinstance(motion, dict) and isinstance(motion.get("profiles"), list), "motion", "invalid profiles")
    result, ids = [], set()
    for profile in motion["profiles"]:
        require(isinstance(profile, dict), "motion", "invalid profile")
        name, provider = profile.get("id"), profile.get("football_provider", "default")
        require(isinstance(name, str) and re.fullmatch(r"[a-z][a-z0-9_]*", name) and name not in ids,
                "motion", "invalid/duplicate profile id")
        require(isinstance(provider, str) and re.fullmatch(r"[a-z][a-z0-9_.:-]*", provider),
                "motion", "invalid football provider id")
        ids.add(name)
        result.append(dict(id=name, policy=relative(profile["policy"]), football_provider=provider))
    require(motion.get("default") in ids, "motion", "missing default profile")
    require(next(p["policy"] for p in result if p["id"] == motion["default"]) == robot["policy"],
            "motion", "default profile must select base policy")
    return result


def select(robot, name=None):
    available = profiles(robot)
    name = name or robot.get("motion", {}).get("default", "default")
    profile = next((p for p in available if p["id"] == name), None)
    require(profile is not None, "motion", f"unknown profile {name}")
    selected = copy.deepcopy(robot)
    selected["motion_profile"], selected["football_provider"] = name, profile["football_provider"]
    if robot["kind"] == "policy":
        selected["policy"] = profile["policy"]
        selected["joints"]["profile"] = profile["policy"]
    return selected


def validate_profiles(files, entry, robot):
    from .packs import ASSETS
    from ._policy_spec import validate_pack
    prefix = ASSETS + entry["root"]
    baseline = files.json(prefix + relative(robot["policy"]))
    for profile in profiles(robot):
        if profile["policy"] == robot["policy"]:
            continue
        selected = select(robot, profile["id"])
        selected.pop("motion", None)
        spec = files.json(prefix + profile["policy"])
        for field in ("mjcf", "model_files", "joints", "bodies", "root_body", "mass", "feet"):
            require(spec.get(field) == baseline.get(field), "motion", f"profiles must share robot plant {field}")
        require(spec["actuation"]["type"] == baseline["actuation"]["type"]
                and spec["actuation"]["actuators"] == baseline["actuation"]["actuators"],
                "motion", "profiles must share actuation mechanism")
        selected["capabilities"].update(
            walk=[*spec["commands"][0]["limits"], spec["commands"][1]["limits"][1], spec["commands"][2]["limits"][1]],
            recovery="recovery" in spec, shotSpeed=spec.get("ball_skill", {}).get("speed", [0, 0]))
        validate_pack(files, entry, selected)
