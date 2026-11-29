import json
import struct

import pytest

from minepilot import _controller_kinds, packs


class Files:
    def __init__(self, data):
        self.data = data

    def read(self, name):
        return self.data[name]

    def json(self, name):
        return json.loads(self.read(name))


def network(inputs, outputs):
    return (struct.pack("<5I", 0x31564D52, 1, inputs, outputs, 1)
            + bytes(inputs * 8) + struct.pack("<2I", inputs, outputs)
            + bytes((inputs * outputs + outputs) * 4))


@pytest.mark.parametrize("kind,count", [("builtin:t2", 5), ("builtin:g1", 4)])
def test_builtin_joint_names_counts_and_fields_come_from_pack(kind, count):
    root = packs.ASSETS + "robots/alternate/"
    t2 = kind == "builtin:t2"
    fields = {key: "custom_" + key for key in
              ("names", "bodies", "defaults", "kp", "kd", "policyIndices",
               "inversePolicyIndices", "actionScale")}
    profile = {fields[key]: [0.1] * count for key in ("defaults", "kp", "kd", "actionScale")}
    profile.update({fields["names"]: [f"joint_{i}" for i in range(count)],
                    fields["bodies"]: ["root"],
                    fields["policyIndices"]: list(range(3 if t2 else count)),
                    fields["inversePolicyIndices"]: list(range(count)), "rootHeight": 1})
    robot = {"joints": dict(fields, profile="profile.json"), "mjcf": "model.xml",
             "parameters": {"manifest": "manifest.json", "walk": "walk.rvmlp",
                            "supine": "supine.rvmlp", "prone": "prone.rvmlp",
                            "recoveryProfile": "recovery.json", "encoder": "encoder.onnx",
                            "decoder": "decoder.onnx", "motions": "motions.json"},
             "visual": {"file": "visuals.json"},
             "capabilities": {"walk": [0, 1, 0, 1], "recovery": False, "dribble": False}}
    data = {"manifest.json": json.dumps({"sourceModelSha256": "0" * 64, "modelFiles": ["model.xml"]}),
            "model.xml": b"model", "profile.json": json.dumps(profile),
            "walk.rvmlp": network(800, 3), "supine.rvmlp": network(164, count),
            "prone.rvmlp": network(164, count),
            "recovery.json": json.dumps({"URDF_TO_LAB": [], "LAB_TO_URDF": [],
                                        "PRONE_ZERO_WAYPOINT_JOINTS": [],
                                        "variants": {"supine": {}, "prone": {}}}),
            "encoder.onnx": b"encoder", "decoder.onnx": b"decoder",
            "motions.json": json.dumps({"stand": {"resource": "stand.bin"}, "walk": {"resource": "walk.bin"}}),
            "stand.bin": b"stand", "walk.bin": b"walk",
            "visuals.json": json.dumps({"meshes": [{"resource": "mesh.bin"}]}), "mesh.bin": b"mesh"}
    files = Files({root + name: value for name, value in data.items()})
    entry = {"kind": kind, "root": "robots/alternate/"}
    _controller_kinds.validate(files, entry, robot)
    profile[fields["kp"]].pop()
    files.data[root + "profile.json"] = json.dumps(profile)
    with pytest.raises(packs.PackError, match="custom_kp"):
        _controller_kinds.validate(files, entry, robot)
