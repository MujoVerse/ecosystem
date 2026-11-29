"""Explicit same-ID gait alternatives; never relabel a network as another provider."""

import hashlib
import json
from pathlib import Path
import shutil
import xml.etree.ElementTree as ET

REVISION = "7bb1462e2ac742eba5c01659b815e2e99fbe617f"
BHUMAN_REVISION = "2e3374ba896da8288607f9a1881b876642fe18b8"


def read(path):
    return json.loads(path.read_text("utf-8"))


def write(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False)+"\n", encoding="utf-8")


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def apply(directory, *, variant, official_export=None):
    if variant == "combined":
        return combined(directory, official_export=official_export)
    from minepilot.packs import ASSETS, Files, manifest_file, record_provenance, validate
    directory = Path(directory)
    files = Files(directory)
    try:
        pointer = manifest_file(files)
    finally:
        files.close()
    manifest = read(directory / pointer)
    if manifest["id"] not in ("k1", "t1") or len(manifest["robots"]) != 1:
        raise ValueError("Gait alternatives are only defined for the existing K1/T1 packs")
    entry = manifest["robots"][0]
    root = directory / ASSETS / entry["root"]
    policy_path, robot_path = root / "policy.json", root / "robot.json"
    policy, metadata = read(policy_path), read(robot_path)
    provenance_path = directory / manifest["provenance"]
    provenance = read(provenance_path)
    label = {"official": ("Official Gait", "官方步态"), "bhuman": ("B-Human Gait", "B-Human 步态")}[variant]
    for language, suffix in zip(("en", "zh"), label):
        metadata["name"][language] = "Booster " + manifest["id"].upper() + " - " + suffix
        manifest["name"][language] = metadata["name"][language] + (" Robot Pack" if language == "en" else "机器人包")
    if variant == "bhuman":
        source = policy.get("reference", {}).get("implementation", "")
        if not policy["observation"].get("layout") == "cyclic_history" or not any(
                "bhuman/BHumanCodeRelease" in s["url"] and s["revision"] == BHUMAN_REVISION for s in provenance["sources"]):
            raise ValueError("B-Human alternative must contain the actual pinned cyclic policy")
        policy["gait"] = {"provider": "bhuman", "revision": BHUMAN_REVISION}
        provenance["sources"].append({"url": "local://MujoVerse/gait-variant", "revision": "bhuman-v1",
                                     "transformations": ["Explicit B-Human gait label; unchanged WALK, ball, plant and recovery resources."]})
    else:
        if official_export is None:
            raise ValueError("Official gait requires --official-gaits from prepare-official-gaits.py")
        export = Path(official_export) / manifest["id"]
        receipt = read(export / "conversion.json")
        if (receipt["revision"] != REVISION or receipt["robot"] != manifest["id"]
                or digest(export / "official-walk.onnx") != receipt["onnx_sha256"]
                or digest(export / "policy.json") != receipt["policy_sha256"]):
            raise ValueError("Changed or unreviewed official gait export")
        official = read(export / "policy.json")
        if official["id"] != entry["id"] or official["joints"] != policy["joints"]:
            raise ValueError("Official gait identity or joint order mismatch")
        if "recovery" in policy:
            official["recovery"] = policy["recovery"]
        official["model_files"] = policy["model_files"]
        official["bodies"] = policy["bodies"]
        official["mass"] = policy["mass"]
        policy = official
        target = root / "official"
        target.mkdir()
        for name in ("official-walk.onnx", "conversion.json", "network-parity.json", "LICENSE"):
            shutil.copyfile(export / name, target / name)
        policy["parity"] = "official/network-parity.json"
        metadata["capabilities"]["walk"] = [*policy["commands"][0]["limits"], policy["commands"][1]["limits"][1], policy["commands"][2]["limits"][1]]
        metadata["capabilities"]["shotSpeed"] = [0, 0]
        xml_path = root / policy["mjcf"]
        xml = ET.parse(xml_path)
        home = xml.getroot().find("./keyframe/key[@name='home']")
        if home is None:
            raise ValueError("Missing accepted home keyframe")
        home.set("qpos", " ".join(map(str, policy["default"]["root_pose"] + policy["default"]["joint_pos"])))
        home.set("ctrl", " ".join(["0"]*len(policy["joints"])))
        xml.write(xml_path, encoding="utf-8", xml_declaration=False)
        prefix = entry["root"] + "official/"
        manifest["files"].append({"glob": prefix+"**", "spdx": "Apache-2.0", "notice": prefix+"LICENSE",
                                  "holder": "Booster Robotics"})
        provenance["sources"].append({
            "url": "https://github.com/BoosterRobotics/booster_deploy", "revision": REVISION,
            "transformations": ["Unchanged official locomotion weights converted to fixed-shape ONNX; "
                                "source-derived joint mapping, defaults, gains, history and command limits. "
                                "Only home keyframe changed in existing serial plant; recovery unchanged. "
                                "B-Human ball skill is retained as inactive data, not advertised."]})
        source_manifest = read(Path(official_export) / "source-manifest.json")
        provenance["imports"].extend(
            {"source": "BoosterRobotics/booster_deploy", "revision": REVISION, **record}
            for record in source_manifest["files"] if manifest["id"] in record["path"] or "/robots/" not in record["path"])
    from speed_defaults import apply_policy, entry as speed_entry
    apply_policy(entry["id"], variant, policy)
    metadata["speed_profile"] = variant
    metadata["capabilities"]["walk"] = speed_entry(entry["id"], variant)["walk"]
    metadata["speed_limits"] = {variant: speed_entry(entry["id"], variant)}
    provenance["sources"].append({
        "url": "local://MujoVerse/motion-speed-limits", "revision": "20261117-v1",
        "transformations": ["WALK commands use documented training ranges or native measured limits; "
                            "network weights, timing, joint actions and conversion receipts are unchanged."]})
    write(policy_path, policy)
    write(robot_path, metadata)
    write(directory / pointer, manifest)
    write(provenance_path, provenance)
    record_provenance(directory)
    validate(directory, ci=False, check_provenance=True)
    return {"gait": variant, "provider_revision": REVISION if variant == "official" else BHUMAN_REVISION,
            "robot_id": entry["id"], "shooting": "ball_skill" in policy, "recovery": "recovery" in policy}


def combined(directory, *, official_export):
    """One physical plant, two independently selectable control contracts."""
    from minepilot.packs import ASSETS, Files, manifest_file, record_provenance, validate
    directory = Path(directory)
    files = Files(directory)
    try:
        pointer = manifest_file(files)
    finally:
        files.close()
    manifest = read(directory / pointer)
    root = directory / ASSETS / manifest["robots"][0]["root"]
    metadata = read(root / "robot.json")
    baseline = read(root / "policy.json")
    xml_path = root / baseline["mjcf"]
    xml = ET.parse(xml_path)
    apply(directory, variant="official", official_export=official_export)
    official = read(root / "policy.json")
    official["default"]["keyframe"] = "official_home"
    keyframes = xml.getroot().find("keyframe")
    if keyframes is None or keyframes.find("./key[@name='official_home']") is not None:
        raise ValueError("Missing/duplicate shared model keyframe")
    ET.SubElement(keyframes, "key", {
        "name": "official_home",
        "qpos": " ".join(map(str, official["default"]["root_pose"] + official["default"]["joint_pos"])),
        "ctrl": " ".join(["0"] * len(official["joints"])),
    })
    xml.write(xml_path, encoding="utf-8", xml_declaration=False)
    baseline["gait"] = {"provider": "bhuman", "revision": BHUMAN_REVISION}
    metadata["motion"] = {"default": "bhuman", "profiles": [
        {"id": "bhuman", "policy": "policy.json"},
        {"id": "official", "policy": "official/policy.json"},
    ]}
    metadata["sole_frames"] = baseline["observation"]["phase"]["soles"]
    write(root / "policy.json", baseline)
    write(root / "official/policy.json", official)
    write(root / "robot.json", metadata)
    from speed_defaults import apply_pack
    apply_pack(directory)
    manifest = read(directory / pointer)
    dependencies = manifest.setdefault("fabric", {}).setdefault("depends", {
        "mujobots": ">=0.5.0", "fabricloader": ">=0.16.10", "mujobots_onnxruntime": "*"})
    dependencies["mujobots_motion_profiles_v1"] = "*"
    manifest["name"] = {"en": "Booster " + manifest["id"].upper() + " Motion Profiles",
                        "zh": "Booster " + manifest["id"].upper() + " 运控配置包"}
    write(directory / pointer, manifest)
    provenance_path = directory / manifest["provenance"]
    provenance = read(provenance_path)
    provenance["sources"].append({
        "url": "local://MujoVerse/motion-profiles", "revision": "v1",
        "transformations": ["One robot identity, plant and visual resource set; independently selected official/B-Human policies. "
                            "Original home retained; official_home added without changing dynamics. "
                            "Official football models remain candidate-only, not executable capabilities."]})
    write(provenance_path, provenance)
    record_provenance(directory)
    validate(directory, ci=False, check_provenance=True)
    return {"gait": "combined", "robot_id": baseline["id"], "motion_profiles": ["bhuman", "official"],
            "default_motion": "bhuman", "recovery": "recovery" in baseline,
            "baseline_models_unchanged": False,
            "serial_plant_changes": "additional official_home keyframe only; shared dynamics and geometry"}
