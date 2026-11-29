"""Optional local image acceptance; no proprietary weights in test fixtures."""

import copy
import hashlib
import json
import os
from pathlib import Path

import pytest

from minepilot.packs import ASSETS, PackError, open_pack, validate
from minepilot._official_football import validate as validate_football


@pytest.fixture
def pack():
    evidence = os.environ.get("MUJOBOTS_FOOTBALL_EVIDENCE")
    if not evidence:
        pytest.skip("Local official football evidence is not selected")
    with open_pack(Path(evidence) / "packs/mujobots-k1-football-local.jar") as pack:
        yield pack


def test_actual_local_pack_advertises_only_two_adapted_sources_per_official_profile(pack):
    validate(pack.files.path, ci=False, check_provenance=True)
    assert not any(m["runtime_enabled"] for m in pack.football_models("booster_k1"))
    official = pack.football_models("booster_k1", motion="official")
    assert len(official) == 12
    assert {m["source"].rpartition("/")[2] for m in official if m["runtime_enabled"]} == {
        "k1_shoot_policy_2.bin", "k1_passing_policy_0.bin"}
    with pytest.raises(PackError, match="unapproved SPDX"):
        validate(pack.files.path, ci=True)


def test_corrupt_weights_and_wrong_binding_are_rejected(pack):
    entry = pack.robot("booster_k1")
    prefix = ASSETS + entry["root"]
    robot = pack.files.json(prefix + "robot.json")
    bad = copy.deepcopy(robot)
    bad["motion"]["profiles"][1]["football_provider"] = "default"
    with pytest.raises(PackError, match="binding"):
        validate_football(pack.files, entry, bad)

    class Overlay:
        def __init__(self, replacements):
            self.replacements = replacements

        def read(self, name):
            return self.replacements[name] if name in self.replacements else pack.files.read(name)

        def json(self, name):
            return json.loads(self.read(name))

    model_path = prefix + "official-football/shoot-0.rvmlp"
    damaged = bytearray(pack.files.read(model_path))
    damaged[-1] ^= 1
    with pytest.raises(PackError, match="actor hash"):
        validate_football(Overlay({model_path: damaged}), entry, robot)
    profile_path = prefix + robot["official_football"]["profile"]
    profile = pack.files.json(profile_path)
    profile["action_indices"][0] = 1
    encoded = json.dumps(profile).encode()
    robot["official_football"]["sha256"] = hashlib.sha256(encoded).hexdigest()
    with pytest.raises(PackError, match="mapping"):
        validate_football(Overlay({profile_path: encoded}), entry, robot)
