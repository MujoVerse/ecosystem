import copy
import json
from pathlib import Path
from types import SimpleNamespace

import pytest

from minepilot._onnx_signature import validate_signature
from minepilot._policy_spec import validate_pack
from minepilot.packs import PackError


def varint(value):
    output = bytearray()
    while value >= 128:
        output.append(value & 127 | 128)
        value >>= 7
    output.append(value)
    return bytes(output)


def scalar(field, value):
    return varint(field << 3) + varint(value)


def message(field, value):
    return varint(field << 3 | 2) + varint(len(value)) + value


def tensor(name, width, dtype):
    shape = message(1, scalar(1, 1)) + message(1, scalar(1, width))
    return message(1, name.encode()) + message(2, message(1, scalar(1, dtype) + message(2, shape)))


def model(input="obs", output="actions", inputs=36, outputs=2, input_type=1, output_type=1):
    return message(7, message(11, tensor(input, inputs, input_type))
                   + message(12, tensor(output, outputs, output_type)))


def spec():
    return json.loads((Path(__file__).parent / "fixtures/policy-spec.json").read_text())


def test_valid_signature_without_optional_dependencies():
    validate_signature(model(), spec())


@pytest.mark.parametrize("changes", [
    {"input": "wrong"}, {"output": "wrong"}, {"inputs": 35}, {"outputs": 3},
    {"input_type": 11}, {"output_type": 11},
])
def test_names_shapes_dtypes_are_rejected(changes):
    with pytest.raises(PackError, match="ONNX"):
        validate_signature(model(**changes), spec())
    # Runtime and CI pack validation both enter this hook before provenance.
    data = spec()
    files = SimpleNamespace(json=lambda _: copy.deepcopy(data),
                            read=lambda name: model(**changes) if name.endswith(".onnx") else b"present")
    robot = {"policy": "policy.json", "mjcf": "model.xml", "joints": {"profile": "policy.json", "names": "joints"}}
    with pytest.raises(PackError, match="ONNX"):
        validate_pack(files, {"id": "fixture", "root": "robots/fixture/"}, robot)


@pytest.mark.parametrize("data", [b"", b"\x3a\x7f", b"\x00", b"\xff" * 16])
def test_malformed_graph_is_rejected(data):
    with pytest.raises(PackError, match="ONNX"):
        validate_signature(data, spec())
