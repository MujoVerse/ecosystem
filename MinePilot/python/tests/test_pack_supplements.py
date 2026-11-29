import hashlib
import importlib.util
import json
from pathlib import Path

import pytest

from minepilot import packs
from minepilot._pack_supplements import supplements


PREFIX = "assets/mujobots/robots/example/"
POINTER = "supplements/booster/catalog.json"
ENTRY = {"id": "example", "kind": "policy", "root": "robots/example/"}


@pytest.fixture
def candidate(tmp_path):
    base = tmp_path / PREFIX / "supplements/booster"
    base.mkdir(parents=True)
    data = b"opaque candidate"
    (base / "model.pt").write_bytes(data)
    catalog = {
        "format": "mujobots-local-supplement", "version": 1, "robot_id": "example",
        "status": "candidate-data-only", "runtime_enabled": False, "source_image": "sha256:" + "a" * 64,
        "files": [{"file": "model.pt", "kind": "recovery-model",
                   "source": "/opt/booster/Gait/lib/K1/k1_fdr.pt",
                   "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}],
    }
    return tmp_path, catalog


def validate(candidate, robot=None):
    root, catalog = candidate
    (root / PREFIX / POINTER).write_text(json.dumps(catalog))
    files = packs.Files(root)
    try:
        return supplements(files, ENTRY, {"supplements": [POINTER]} if robot is None else robot)
    finally:
        files.close()


def test_ordinary_pack_unchanged(candidate):
    assert validate(candidate, {}) == []


def test_catalog_is_read_without_loading_model(candidate):
    result = validate(candidate)
    assert result == [candidate[1]]
    assert result[0]["runtime_enabled"] is False


@pytest.mark.parametrize("change", [
    lambda c: c.update(runtime_enabled=True),
    lambda c: c.update(runtime_enabled=0),
    lambda c: c.update(robot_id="another_robot"),
    lambda c: c.update(source_image="latest"),
    lambda c: c["files"][0].update(file="../model.pt"),
    lambda c: c["files"][0].update(sha256="a" * 64),
    lambda c: c["files"][0].update(bytes=True),
    lambda c: c["files"][0].update(kind="executable"),
    lambda c: c["files"][0].update(source="/opt/booster/Gait/../secret"),
    lambda c: c["files"].append(dict(c["files"][0])),
])
def test_invalid_candidates_rejected(candidate, change):
    change(candidate[1])
    with pytest.raises(packs.PackError):
        validate(candidate)


def test_changed_payload_rejected(candidate):
    (candidate[0] / PREFIX / "supplements/booster/model.pt").write_bytes(b"changed payload!")
    with pytest.raises(packs.PackError, match="hash/size"):
        validate(candidate)


@pytest.mark.parametrize("pointers", [[{}], [POINTER, POINTER], ["../catalog.json"], "bad"])
def test_invalid_pointer_lists(candidate, pointers):
    with pytest.raises(packs.PackError):
        validate(candidate, {"supplements": pointers})


def test_robot_pack_reader_returns_verified_catalog(candidate):
    root, catalog = candidate
    validate(candidate)
    (root / PREFIX / "robot.json").write_text(json.dumps({"supplements": [POINTER]}))
    manifest = root / "assets/mujobots/packs/example.json"
    manifest.parent.mkdir(parents=True)
    manifest.write_text(json.dumps({"robots": [ENTRY], "exhibits": []}))
    with packs.open_pack(root) as pack:
        assert pack.supplements("example") == [catalog]


def test_cli_reads_catalog_without_inference(candidate, capsys):
    root, catalog = candidate
    validate(candidate)
    (root / PREFIX / "robot.json").write_text(json.dumps({"supplements": [POINTER]}))
    manifest = root / "assets/mujobots/packs/example.json"
    manifest.parent.mkdir(parents=True)
    manifest.write_text(json.dumps({"robots": [ENTRY], "exhibits": []}))
    assert packs.main(["pack", "supplements", str(root), "example"]) == 0
    assert json.loads(capsys.readouterr().out) == [catalog]


def test_only_robot_specific_model_families_are_selected():
    script = Path(__file__).resolve().parents[3] / "MujoBots/scripts/booster_supplements.py"
    spec = importlib.util.spec_from_file_location("booster_supplements_test", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    classify = module.asset_kind
    base = "/opt/booster/Gait/"
    assert classify("K1", base + "lib/K1/k1_fdr.pt") == "recovery-model"
    assert classify("K1", base + "lib/K1/faceup_joint.pt") == "recovery-reference"
    assert classify("K1", base + "lib/k1_shoot_policy_2.bin") == "ball-model"
    assert classify("T1", base + "lib/T1_vmp_side_kick") == "ball-model"
    assert classify("T1", base + "lib/rma_run_goalie_lateral") == "ball-model"
    assert classify("T2", base + "lib/T2/model_2026-04-08_19-41-14_v2_knee80_distance") == "walk-model"
    assert classify("T2", base + "lib/k1_shoot_policy_2.bin") is None
    assert classify("K1", base + "lib/librsm_modules.so") is None
