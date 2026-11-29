"""Exercise the examples' actual selectors against the bridge's bare robot ids."""
import ast
from pathlib import Path
from types import SimpleNamespace

import pytest


@pytest.mark.parametrize("example", ["walk_square", "body_stream", "recover_after_fall"])
def test_examples_select_loaded_bare_robot_ids(example):
    source = Path(__file__).parents[1] / "examples" / f"{example}.py"
    tree = ast.parse(source.read_text())
    selector = next(node for node in ast.walk(tree) if isinstance(node, ast.GeneratorExp)
                    and any(isinstance(value, ast.Attribute) and value.attr == "list_robots"
                            for value in ast.walk(node)))
    entries = [
        {"uuid": "legacy", "type": "mujobots:t2", "loaded": True, "controlled_by": "none"},
        {"uuid": "unloaded", "type": "t2", "loaded": False, "controlled_by": "none"},
        {"uuid": "selected", "type": "t2", "loaded": True, "controlled_by": "none"},
    ]
    namespace = {"client": SimpleNamespace(list_robots=lambda: entries),
                 "args": SimpleNamespace(robot=None, type="t2")}
    result = list(eval(compile(ast.Expression(selector), str(source), "eval"), namespace))
    assert [robot["uuid"] for robot in result] == ["selected"]
