"""Optional acceptance of source-pinned T1 ordinary and fancy contracts."""
import copy
import os
from pathlib import Path
import pytest
from minepilot.packs import ASSETS, PackError, open_pack, validate
from minepilot._official_football import validate as validate_football

@pytest.fixture
def t1_pack():
    path=os.environ.get("MUJOBOTS_T1_FOOTBALL_PACK")
    if not path:
        pytest.skip("Select an explicitly local T1 football pack")
    with open_pack(Path(path)) as pack:
        yield pack

def test_only_sources_present_in_the_selected_runtime_contract_are_enabled(t1_pack):
    validate(t1_pack.files.path,ci=False,check_provenance=True)
    assert not any(m["runtime_enabled"] for m in t1_pack.football_models("booster_t1"))
    models=t1_pack.football_models("booster_t1",motion="official")
    assert len(models)==7
    entry=t1_pack.robot("booster_t1")
    robot=t1_pack.files.json(ASSETS+entry["root"]+"robot.json")
    expected={"T1_vmp_forward_kick","T1_vmp_side_kick"}
    declaration=robot["official_football"]
    if declaration.get("fancy_kick"):expected.add("T1_vmp_fancy_kick")
    if declaration.get("goalkeep"):expected|={"rma_run_goalie_lateral","rma_run_goalie_lateral2"}
    if declaration.get("fancy_forward"):expected.add("T1_vmp_fancy_forward_kick")
    assert {m["source"].rpartition("/")[2] for m in models if m["runtime_enabled"]}==expected

def test_runtime_declaration_must_match_independent_fancy_contract(t1_pack):
    entry=t1_pack.robot("booster_t1")
    robot=t1_pack.files.json(ASSETS+entry["root"]+"robot.json")
    for value in (False,1,"true"):
        bad=copy.deepcopy(robot);bad["official_football"]["fancy_kick"]=value
        with pytest.raises(PackError,match="fancy declaration"):
            validate_football(t1_pack.files,entry,bad)

def test_each_extended_declaration_is_strictly_typed_and_matches_the_contract(t1_pack):
    entry=t1_pack.robot("booster_t1")
    robot=t1_pack.files.json(ASSETS+entry["root"]+"robot.json")
    for name,label in (("goalkeep","goalie"),("short_pass","pass"),("fancy_forward","fancy-forward")):
        if not robot["official_football"].get(name):continue
        for value in (False,1,"true"):
            bad=copy.deepcopy(robot);bad["official_football"][name]=value
            with pytest.raises(PackError,match=label+" declaration"):validate_football(t1_pack.files,entry,bad)
