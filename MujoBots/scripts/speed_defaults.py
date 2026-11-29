"""Apply audited training/measured WALK defaults without modifying models or conversion receipts."""

import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def write_if_changed(path, data):
    contents = (json.dumps(data, indent=2, ensure_ascii=False) + "\n").encode("utf-8")
    if path.read_bytes() != contents:
        path.write_bytes(contents)


def entry(robot, profile):
    registry = read(ROOT / "motion-speed-limits.json")
    return registry["robots"][robot][profile]


def apply_policy(robot, profile, policy):
    defaults = entry(robot, profile)
    low, high, lateral, yaw = defaults["walk"]
    policy["commands"] = [
        {"name": name, "limits": list(limits)}
        for name, limits in zip(("vx", "vy", "yaw"), ((low, high), (-lateral, lateral), (-yaw, yaw)))
    ]
    policy.setdefault("reference", {})["speed_basis"] = defaults["basis"]


def apply_pack(directory):
    """Keep robot metadata, each selectable policy and the published audit in sync."""
    directory = Path(directory)
    registry = read(ROOT / "motion-speed-limits.json")["robots"]
    applied = False
    for path in (directory / "assets/mujobots/robots").glob("*/robot.json"):
        metadata = read(path)
        robot = metadata["id"]
        if robot not in registry:
            continue
        applied = True
        profiles = metadata.get("motion", {}).get("profiles")
        if profiles is None:
            profile = metadata.get("speed_profile", "bhuman" if robot in ("booster_k1", "booster_t1") else "default")
            metadata["speed_profile"] = profile
            profiles = [{"id": profile, "policy": metadata.get("policy")}]
        default = metadata.get("motion", {}).get("default", profiles[0]["id"])
        for profile in profiles:
            defaults = registry[robot][profile["id"]]
            if metadata["kind"] == "policy":
                policy_path = path.parent / profile["policy"]
                policy = read(policy_path)
                apply_policy(robot, profile["id"], policy)
                write_if_changed(policy_path, policy)
            if profile["id"] == default:
                metadata["capabilities"]["walk"] = defaults["walk"]
        metadata["speed_limits"] = {profile["id"]: registry[robot][profile["id"]] for profile in profiles}
        write_if_changed(path, metadata)
    if applied:
        manifest = read(next((directory / "assets/mujobots/packs").glob("*.json")))
        path = directory / manifest["provenance"]
        provenance = read(path)
        source = {
            "url": "local://MujoVerse/motion-speed-limits", "revision": "20261117-v1",
            "transformations": [
                "WALK commands and metadata use documented training ranges or native measured limits. "
                "Policy weights, observations, joint actions and control timing are unchanged."
            ],
        }
        if not any(item["url"] == source["url"] and item["revision"] == source["revision"] for item in provenance["sources"]):
            provenance["sources"].append(source)
        write_if_changed(path, provenance)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packs", nargs="+", type=Path)
    args = parser.parse_args()
    for pack in args.packs:
        apply_pack(pack)
