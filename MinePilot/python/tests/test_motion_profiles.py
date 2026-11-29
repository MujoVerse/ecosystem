import copy
from unittest.mock import patch

import pytest

from minepilot._motion_profiles import profiles, select, validate_profiles
from minepilot.packs import PackError


def robot():
    return {
        "id": "fixture", "kind": "policy", "mjcf": "model.xml", "policy": "policy.json",
        "joints": {"profile": "policy.json", "names": "joints"}, "visual": {"file": "visuals.json"},
        "motion": {"default": "bhuman", "profiles": [
            {"id": "bhuman", "policy": "policy.json"},
            {"id": "official", "policy": "official/policy.json", "football_provider": "vendor"}]},
    }


def test_selection_preserves_identity_and_plant():
    original = robot()
    selected = select(original, "official")
    for field in ("id", "kind", "mjcf", "visual"):
        assert selected[field] == original[field]
    assert selected["policy"] == selected["joints"]["profile"] == "official/policy.json"
    assert selected["football_provider"] == "vendor"
    assert original == robot()
    assert select(original)["motion_profile"] == "bhuman"


def test_legacy_pack_has_one_default_profile():
    original = robot()
    del original["motion"]
    assert profiles(original) == [{"id": "default", "policy": "policy.json", "football_provider": "default"}]
    assert select(original)["policy"] == "policy.json"


@pytest.mark.parametrize("change", [
    lambda r: r["motion"].update(default="missing"),
    lambda r: r["motion"]["profiles"].append(copy.deepcopy(r["motion"]["profiles"][0])),
    lambda r: r["motion"]["profiles"][1].update(policy="../outside.json"),
    lambda r: r["motion"]["profiles"][0].update(policy="other.json"),
    lambda r: r["motion"]["profiles"][1].update(football_provider="../outside"),
    lambda r: r.update(kind="builtin:t2"),
])
def test_invalid_profile_contract_rejected(change):
    original = robot()
    change(original)
    with pytest.raises(PackError):
        profiles(original)


def test_no_fallback_when_requested_profile_is_missing():
    with pytest.raises(PackError):
        select(robot(), "missing")


def policy_pair():
    base = {
        "mjcf": "model.xml", "model_files": ["model.xml"], "joints": ["joint"], "bodies": ["root"],
        "root_body": "root", "mass": 1, "feet": [],
        "actuation": {"type": "pd", "actuators": ["motor"]},
        "commands": [{"limits": [-1, 1]}, {"limits": [-1, 1]}, {"limits": [-1, 1]}],
    }
    return base, copy.deepcopy(base)


class ProfilesFiles:
    def __init__(self, base, alternate):
        self.base, self.alternate = base, alternate

    def json(self, name):
        return self.alternate if name.endswith("/official/policy.json") else self.base


@pytest.mark.parametrize("field,value", [
    ("mjcf", "other.xml"), ("model_files", ["other.xml"]), ("joints", ["other"]),
    ("bodies", ["other"]), ("root_body", "other"), ("mass", 2), ("feet", ["other"]),
    ("actuation", {"type": "position", "actuators": ["motor"]}),
    ("actuation", {"type": "pd", "actuators": ["other"]}),
])
def test_alternate_profile_cannot_replace_the_physical_plant(field, value):
    base, alternate = policy_pair()
    alternate[field] = value
    with pytest.raises(PackError, match="profiles must share"):
        validate_profiles(ProfilesFiles(base, alternate), {"root": "robots/fixture/"}, robot())


def test_alternate_profile_gets_full_policy_validation_not_just_default_validation():
    base, alternate = policy_pair()
    definition = robot()
    definition["capabilities"] = {}
    with patch("minepilot._policy_spec.validate_pack") as validate:
        validate_profiles(ProfilesFiles(base, alternate), {"root": "robots/fixture/"}, definition)
    validate.assert_called_once()
    selected = validate.call_args.args[2]
    assert selected["policy"] == "official/policy.json"
    assert selected["capabilities"]["shotSpeed"] == [0, 0]
    assert "motion" not in selected
