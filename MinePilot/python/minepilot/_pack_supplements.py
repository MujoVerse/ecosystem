"""Integrity checks for inert, source-pinned robot development assets."""

import hashlib
import re

from .packs import ASSETS, relative, require


def supplements(files, entry, robot):
    pointers = robot.get("supplements", [])
    require(isinstance(pointers, list) and all(isinstance(p, str) for p in pointers)
            and len(set(pointers)) == len(pointers),
            "supplement", "catalog pointers must be a unique list")
    result = []
    prefix = ASSETS + entry["root"]
    for pointer in pointers:
        relative(pointer)
        require(pointer.startswith("supplements/") and pointer.endswith("/catalog.json"),
                "supplement", "catalog must live under the robot's supplements directory")
        catalog = files.json(prefix + pointer)
        require(catalog.get("format") == "mujobots-local-supplement"
                and type(catalog.get("version")) is int and catalog["version"] == 1
                and catalog.get("robot_id") == entry["id"], "supplement", "catalog identity")
        require(catalog.get("status") == "candidate-data-only"
                and catalog.get("runtime_enabled") is False,
                "supplement", "candidate assets must not enable runtime capabilities")
        image = catalog.get("source_image")
        require(isinstance(image, str) and re.fullmatch(r"sha256:[0-9a-f]{64}", image),
                "supplement", "pinned source image required")
        records = catalog.get("files")
        require(isinstance(records, list) and records, "supplement", "empty file catalog")
        seen = set()
        base = prefix + pointer.removesuffix("catalog.json")
        for record in records:
            require(isinstance(record, dict), "supplement", "file record must be an object")
            name = relative(record.get("file"))
            require(name not in seen and name != "catalog.json", "supplement", "duplicate file")
            seen.add(name)
            require(record.get("kind") in ("recovery-model", "recovery-reference", "motion",
                                          "ball-model", "walk-model", "config"),
                    "supplement", "unknown asset kind")
            source = record.get("source")
            require(isinstance(source, str) and source.startswith("/opt/booster/Gait/")
                    and all(part not in ("", ".", "..") for part in source[1:].split("/"))
                    and "\\" not in source, "supplement", "invalid original image path")
            digest = record.get("sha256")
            require(isinstance(digest, str) and re.fullmatch(r"[0-9a-f]{64}", digest),
                    "supplement", "invalid SHA-256")
            require(type(record.get("bytes")) is int and record["bytes"] > 0,
                    "supplement", "positive file size required")
            data = files.read(base + name)
            require(len(data) == record["bytes"] and hashlib.sha256(data).hexdigest() == digest,
                    "supplement", f"file hash/size mismatch: {name}")
        result.append(catalog)
    return result
