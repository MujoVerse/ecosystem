"""Stage pinned local Booster assets inside an existing robot pack identity."""

import hashlib
import json
from pathlib import Path
import re
import shutil


IMAGE = "sha256:cf69bc9d2baafa216d55a9e2f62781329a0dfcccae42ae58bfd3ac1000cdde9c"
MANIFEST_SHA256 = "1de757d649abaf34b11b07a08949d37eb43c4b35cda631e1669075288dcb69ec"
CATALOG = "supplements/booster-20261116/catalog.json"
LICENSE = "LicenseRef-Booster-Image-Local-Unreviewed"
REGISTRY = "booster-robotics-registry.cn-beijing.cr.aliyuncs.com/virtual-robot/virtual-robot"
NOTICE = """Booster image assets: local development candidates only.

Source: virtual-robot:0.6.5-beta
Image: sha256:cf69bc9d2baafa216d55a9e2f62781329a0dfcccae42ae58bfd3ac1000cdde9c
Copyright remains with Booster Robotics and the respective asset owners.
No additional redistribution grant has been established for these files.
The public booster_assets model licence is not applied to these firmware assets.
This notice is not a licence grant. Do not publish this local supplemented pack.

Models, trajectories and configuration are preserved byte-for-byte.
They are candidate data, not enabled robot capabilities. Observation layout,
mechanism mapping, controller timing and physical acceptance remain incomplete.
"""


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def asset_kind(robot, source):
    """Explicit model families only; never include SDK, binaries or system files."""
    root = "/opt/booster/Gait/"
    if source.startswith(root + "configs/" + robot + "/"):
        name = Path(source).name
        if source.endswith(".txt"):
            return "motion"
        if name in ("common_module_options.lua", "common_graph_define.lua",
                    "robot.urdf", "config.lua"):
            return "config"
    if source.startswith(root + "lib/" + robot + "/"):
        name = Path(source).name
        if robot in ("K1", "T1"):
            if name == robot.lower() + "_fdr.pt":
                return "recovery-model"
            if re.fullmatch(r"(faceup|facedown)_(joint|grav|height)\.pt", name):
                return "recovery-reference"
        if robot == "T2" and name.startswith("model_"):
            return "walk-model"
    name = Path(source).name
    if source.startswith(root + "lib/") and "/" not in source.removeprefix(root + "lib/"):
        if robot == "K1" and re.fullmatch(r"k1_(kick|shoot|passing)_policy_[A-Za-z0-9_]+\.bin", name):
            return "ball-model"
        if robot == "T1" and (name.startswith("T1_vmp_") and "kick" in name
                             or name.startswith("rma_run_goalie_")):
            return "ball-model"
    return None


def stage(directory, destination, source, *, robot, recovery=None):
    """Clone the existing pack, verify inputs, add inert catalogs and provenance."""
    directory, destination, source = map(Path, (directory, destination, source))
    if robot not in ("K1", "T1", "T2"):
        raise ValueError("Unsupported Booster robot " + str(robot))
    manifest_path = source / "manifest.json"
    if digest(manifest_path) != MANIFEST_SHA256:
        raise ValueError("Extraction manifest differs from the reviewed snapshot")
    source_manifest = json.loads(manifest_path.read_text("utf-8"))
    selected = []
    for record in source_manifest["files"]:
        if record["image"] != IMAGE:
            continue
        kind = asset_kind(robot, record["source"])
        if kind:
            selected.append((record, kind))
    if not selected:
        raise ValueError("No matching pinned assets")
    for record, _ in selected:
        local = source / record["local"]
        if not local.resolve().is_relative_to(source.resolve()) or local.is_symlink():
            raise ValueError("Unsafe extraction path")
        if local.stat().st_size != record["bytes"] or digest(local) != record["sha256"]:
            raise ValueError("Extracted source hash mismatch: " + record["local"])
    if destination.exists():
        raise FileExistsError("Staging destination already exists: " + str(destination))
    from minepilot.packs import ASSETS, Files, manifest_file, record_provenance, relative, validate
    validate(directory, ci=False)
    files = Files(directory)
    try:
        pointer = manifest_file(files)
        manifest = files.json(pointer)
    finally:
        files.close()
    if len(manifest["robots"]) != 1 or manifest["exhibits"]:
        raise ValueError("Expected a single existing live robot pack")
    entry = manifest["robots"][0]
    expected = "t2" if robot == "T2" else "booster_" + robot.lower()
    if entry["id"] != expected:
        raise ValueError("Unexpected pack robot identity")
    prefix = ASSETS + relative(entry["root"])
    shutil.copytree(directory, destination, symlinks=False, ignore=shutil.ignore_patterns("__pycache__", ".DS_Store"))
    root = destination / prefix
    robot_path = root / "robot.json"
    metadata = json.loads(robot_path.read_text("utf-8"))
    original_capabilities = dict(metadata["capabilities"])
    supplements = metadata.setdefault("supplements", [])
    if CATALOG not in supplements:
        supplements.append(CATALOG)
    write_json(robot_path, metadata)
    catalog_root = root / CATALOG.removesuffix("catalog.json")
    catalog_root.mkdir(parents=True, exist_ok=True)
    records = []
    for record, kind in selected:
        target = record["source"].removeprefix("/opt/booster/Gait/")
        path = catalog_root / relative(target)
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source / record["local"], path)
        records.append({"file": target, "kind": kind, "source": record["source"],
                        "bytes": record["bytes"], "sha256": record["sha256"]})
    write_json(root / CATALOG, {
        "format": "mujobots-local-supplement", "version": 1, "robot_id": entry["id"],
        "status": "candidate-data-only", "runtime_enabled": False, "source_image": IMAGE,
        "files": records,
        "pending": ["controller-observation-contract", "serial-parallel-joint-mapping",
                    "inference-parity", "native-physics-acceptance", "redistribution-review"],
    })
    (catalog_root / "NOTICE").write_text(NOTICE, encoding="utf-8")
    relative_root = entry["root"] + CATALOG.removesuffix("catalog.json")
    manifest["files"].append({"glob": relative_root + "**", "spdx": LICENSE,
                              "notice": relative_root + "NOTICE", "holder": "Booster Robotics / original owners"})
    write_json(destination / pointer, manifest)
    provenance_path = destination / relative(manifest["provenance"])
    provenance = json.loads(provenance_path.read_text("utf-8"))
    provenance["sources"].append({
        "url": "docker://" + REGISTRY, "revision": IMAGE,
        "transformations": ["Selected unchanged local image assets; inert candidate catalog only. "
                            "Existing robot identity, active models and capabilities retained."],
    })
    provenance.setdefault("imports", []).extend(
        {"source": REGISTRY, "revision": IMAGE, "path": record["source"], "sha256": record["sha256"]}
        for record, _ in selected)
    changed = {pointer, manifest["provenance"], prefix + "robot.json"}
    if recovery is not None:
        if robot not in ("K1", "T1"):
            raise ValueError("Only K1/T1 have an accepted serial recovery export")
        recovery = Path(recovery) / robot.lower()
        profile = json.loads((recovery / "recovery.json").read_text("utf-8"))
        policy_path = root / metadata["policy"]
        policy = json.loads(policy_path.read_text("utf-8"))
        from minepilot._booster_recovery_spec import validate as validate_recovery
        validate_recovery(profile, policy["joints"], (recovery / "recovery.rvmlp").read_bytes())
        original_network = next(r for r, _ in selected if r["source"].endswith(f"/{robot.lower()}_fdr.pt"))
        original_config = next(r for r, _ in selected if r["source"].endswith("/common_module_options.lua"))
        if (profile["source_network_sha256"] != original_network["sha256"]
                or profile["source_config_sha256"] != original_config["sha256"]):
            raise ValueError("Recovery export is not from the pinned image")
        active = root / "recovery/booster-20261117"
        active.mkdir(parents=True)
        for name in ("recovery.json", "recovery.rvmlp"):
            shutil.copyfile(recovery / name, active / name)
        (active / "NOTICE").write_text(
            NOTICE + "\nThis derived serial FDR export is active only under its separately validated recovery contract.\n",
            encoding="utf-8")
        policy["recovery"] = {"kind": "booster-serial-fdr-v1",
                              "profile": "recovery/booster-20261117/recovery.json",
                              "sha256": digest(active / "recovery.json")}
        write_json(policy_path, policy)
        metadata["capabilities"]["recovery"] = True
        write_json(robot_path, metadata)
        relative_active = entry["root"] + "recovery/booster-20261117/"
        manifest["files"].append({"glob": relative_active + "**", "spdx": LICENSE,
                                 "notice": relative_active + "NOTICE", "holder": "Booster Robotics / original owners"})
        write_json(destination / pointer, manifest)
        provenance["sources"][-1]["transformations"].append(
            "Exported unchanged K1/T1 encoder/actor weights and tensor references; "
            "enabled independently validated serial FDR runtime. Original WALK/ball/MJCF retained.")
        changed.add(prefix + metadata["policy"])
    write_json(provenance_path, provenance)
    record_provenance(destination)
    validate(destination, ci=False, check_provenance=True)
    current = json.loads(robot_path.read_text("utf-8"))
    expected_capabilities = dict(original_capabilities, recovery=True) if recovery else original_capabilities
    if current["capabilities"] != expected_capabilities:
        raise ValueError("Supplement staging changed capabilities")
    for original in directory.rglob("*"):
        if original.is_file() and original.name != ".DS_Store":
            rel = original.relative_to(directory).as_posix()
            if rel not in changed and digest(original) != digest(destination / rel):
                raise ValueError("Staging altered an existing pack file: " + rel)
    return {"robot_id": entry["id"], "base_version": manifest["version"],
            "files": len(records), "bytes": sum(r["bytes"] for r in records),
            "source_image": IMAGE, "runtime_enabled": recovery is not None,
            "baseline_models_unchanged": True}
