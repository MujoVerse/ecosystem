"""Robot pack format 1 validator. No game, network or optional dependencies.

Paths in files/glob and notice are relative to assets/mujobots; provenance is
relative to the mod root. ** crosses directories; * and ? do not.
"""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import hashlib
import io
import json
import math
from pathlib import Path, PureWindowsPath
import re
import struct
import sys
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED, BadZipFile

ASSETS = "assets/mujobots/"
DATA = Path(__file__).with_name("pack_data")


class PackError(ValueError):
    pass


def require(ok, rule, message):
    if not ok:
        raise PackError(f"{rule}: {message}")


def relative(path):
    require(isinstance(path, str) and path and not path.startswith("/")
            and not PureWindowsPath(path).drive and "\\" not in path
            and all(p not in ("", ".", "..") for p in path.rstrip("/").split("/")),
            "schema", f"unsafe path {path!r}")
    return path


def glob_match(path, pattern):
    relative(pattern)
    tokens = re.split(r"(\*\*|\*|\?)", pattern)
    return re.fullmatch("".join({"**": ".*", "*": "[^/]*", "?": "[^/]"}.get(t, re.escape(t)) for t in tokens), path) is not None


class Files:
    def __init__(self, path):
        self.path = Path(path)
        self.zip = ZipFile(path) if self.path.is_file() else None
        names = ([i.filename for i in self.zip.infolist() if not i.is_dir()] if self.zip else
                 [p.relative_to(path).as_posix() for p in self.path.rglob("*")
                  if p.is_file() and ".git" not in p.relative_to(path).parts and p.name != ".DS_Store"])
        require(len(names) == len(set(names)), "schema", "duplicate archive entries")
        for name in names:
            relative(name)
        self.names = set(names)
        if not self.zip:
            require(all((self.path / n).resolve().is_relative_to(self.path.resolve()) for n in names), "schema", "symlink escapes pack directory")

    def read(self, name):
        relative(name)
        require(name in self.names, "coverage", f"missing file {name}")
        return self.zip.read(name) if self.zip else (self.path / name).read_bytes()

    def json(self, name):
        data = self.read(name)
        try:
            return json.loads(data)
        except (ValueError, UnicodeError) as error:
            raise PackError(f"schema: invalid JSON in {name}: {error}") from error

    def close(self):
        if self.zip:
            self.zip.close()


def manifest_file(files):
    """Find the manifest in a portable directory or its Fabric wrapper."""
    if "fabric.mod.json" in files.names:
        mod = files.json("fabric.mod.json")
        pointer = mod.get("custom", {}).get("mujobots:pack")
    else:
        candidates = sorted(n for n in files.names if n.startswith(ASSETS + "packs/")
                            and n.endswith(".json"))
        require(len(candidates) == 1, "schema", "expected one pack manifest")
        pointer = candidates[0]
    require(isinstance(pointer, str) and pointer.startswith(ASSETS + "packs/")
            and pointer.endswith(".json"), "schema", "missing custom.mujobots:pack pointer")
    return relative(pointer)


def fabric_metadata(manifest, pointer):
    """Fabric metadata is derived entirely from the pack manifest."""
    fabric = manifest.get("fabric", {})
    mod = {"schemaVersion": 1, "id": fabric.get("id", "mujobots_" + manifest["id"]),
           "version": manifest["version"], "name": manifest["name"]["en"],
           "environment": "*", "license": manifest.get("license", "Apache-2.0"),
           "depends": fabric.get("depends", {"mujobots": ">=0.5.0", "fabricloader": ">=0.16.10"}),
           "custom": {"mujobots:pack": pointer}}
    if manifest.get("jars"):
        mod["jars"] = manifest["jars"]
    return mod


class RobotPack:
    """Read pack data without Minecraft. Close after use (or use a with block)."""
    def __init__(self, path):
        self.files = Files(path)
        try:
            self.manifest = self.files.json(manifest_file(self.files))
        except Exception:
            self.files.close()
            raise

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        self.close()

    def close(self):
        self.files.close()

    def robot(self, robot_id):
        for entry in self.manifest["robots"] + self.manifest["exhibits"]:
            if entry["id"] == robot_id:
                return entry
        raise PackError(f"schema: unknown robot {robot_id}")

    def mjcf(self, robot_id):
        """Return the MJCF path relative to the pack root, for sim2sim tools."""
        entry = self.robot(robot_id)
        root = ASSETS + relative(entry["root"])
        model = entry.get("mjcf") if entry["kind"] == "exhibit" else self.files.json(root + "robot.json")["mjcf"]
        require(isinstance(model, str), "schema", f"robot {robot_id} has no MJCF")
        name = root + relative(model)
        self.files.read(name)
        return name

    def policies(self, robot_id):
        """Return declared policy files as channel -> bytes, without inference."""
        entry = self.robot(robot_id)
        root = ASSETS + relative(entry["root"])
        return {channel: self.files.read(root + relative(name))
                for channel, name in entry.get("policies", {}).items()}

    def supplements(self, robot_id):
        """Return verified inert development catalogs, never executable capabilities."""
        from ._pack_supplements import supplements
        entry = self.robot(robot_id)
        robot = self.files.json(ASSETS + relative(entry["root"]) + "robot.json")
        return supplements(self.files, entry, robot)

    def motion_profiles(self, robot_id):
        """Available control profiles sharing this robot's model and visual resources."""
        from ._motion_profiles import profiles
        entry = self.robot(robot_id)
        return profiles(self.files.json(ASSETS + relative(entry["root"]) + "robot.json"))

    def football_models(self, robot_id, *, motion=None):
        """Source inventory and adapted bindings for the selected motion profile."""
        from ._official_football import active_sources
        entry = self.robot(robot_id)
        robot = self.files.json(ASSETS + relative(entry["root"]) + "robot.json")
        active = active_sources(self.files, entry, robot, motion)
        result = []
        for catalog in self.supplements(robot_id):
            for record in catalog["files"]:
                if record["kind"] == "ball-model":
                    enabled = (record["source"], record["sha256"]) in active
                    result.append(dict(record, status="adapted-close-range" if enabled else "candidate-data-only",
                                       runtime_enabled=enabled, source_image=catalog["source_image"]))
        return result

    @contextmanager
    def directory(self):
        """Expose real paths, including MJCF's relative mesh/include references."""
        if not self.files.zip:
            yield self.files.path
        else:
            with tempfile.TemporaryDirectory(prefix="minepilot-pack-") as temp:
                root = Path(temp)
                for name in sorted(self.files.names):
                    target = root / name
                    target.parent.mkdir(parents=True, exist_ok=True)
                    target.write_bytes(self.files.read(name))
                yield root


def open_pack(path):
    return RobotPack(path)


def record_provenance(path):
    files = Files(path)
    try:
        manifest = files.json(manifest_file(files))
        name = relative(manifest["provenance"])
        provenance = files.json(name)
        provenance["files"] = {n: hashlib.sha256(files.read(n)).hexdigest()
                               for n in sorted(files.names - {name, "META-INF/MANIFEST.MF"})}
        (Path(path) / name).write_text(json.dumps(provenance, indent=2) + "\n")
    finally:
        files.close()


def build_pack(path, output, *, version=None, ci=False):
    """Wrap a directory reproducibly, then apply the validator to the result.

    Runtime/schema validation always runs. CI additionally checks licence review
    and restricted paths, content and hashes, just as `pack validate --ci` does.
    """
    path, output = Path(path), Path(output)
    require(path.is_dir(), "schema", "pack build needs a directory")
    require(not output.resolve().is_relative_to(path.resolve()), "schema", "output must be outside the pack directory")
    files = Files(path)
    try:
        pointer = manifest_file(files)
        manifest = files.json(pointer)
        if version is not None:
            manifest["version"] = version
        metadata = fabric_metadata(manifest, pointer)
        data = {n: files.read(n) for n in sorted(files.names)}
        data[pointer] = (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode()
        data["fabric.mod.json"] = (json.dumps(metadata, indent=2, ensure_ascii=False) + "\n").encode()
        provenance_name = relative(manifest["provenance"])
        provenance = files.json(provenance_name)
        provenance["files"] = {n: hashlib.sha256(value).hexdigest() for n, value in sorted(data.items())
                               if n not in (provenance_name, "META-INF/MANIFEST.MF")}
        data[provenance_name] = (json.dumps(provenance, indent=2) + "\n").encode()
    except (KeyError, TypeError, AttributeError) as error:
        raise PackError(f"schema: malformed pack field: {error}") from error
    finally:
        files.close()
    output.parent.mkdir(parents=True, exist_ok=True)
    # Invalid inputs never replace an existing deliverable.
    with tempfile.TemporaryDirectory(prefix=".minepilot-build-", dir=output.parent) as temp:
        candidate = Path(temp) / "pack.jar"
        with ZipFile(candidate, "w", compression=ZIP_DEFLATED, compresslevel=9) as archive:
            for name, value in sorted(data.items()):
                info = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                info.compress_type = ZIP_DEFLATED
                info.external_attr = 0o100644 << 16
                archive.writestr(info, value, compresslevel=9)
        result = validate(candidate, ci=ci, check_provenance=True)
        candidate.replace(output)
    return result


def exhibit(files, entry):
    root = ASSETS + entry["root"]
    robot = files.json(root + "robot.json")
    require(robot.get("format") == "mujobots-exhibit" and robot.get("version") == 1
            and robot.get("id") == entry["id"], "exhibit", "robot.json identity/format mismatch")
    for key in ("name", "nameZh", "maker", "category", "licenseSpdx", "source", "blurb", "blurbZh"):
        require(isinstance(robot.get(key), str), "exhibit", f"missing string {key}")
    require("year" in robot and (robot["year"] is None or type(robot["year"]) is int)
            and type(robot.get("dof")) is int and robot["dof"] >= 0
            and type(robot.get("heightMetres")) in (int, float) and math.isfinite(robot["heightMetres"]) and robot["heightMetres"] > 0,
            "exhibit", "invalid year/dof/heightMetres")
    bodies = robot.get("bodies")
    require(isinstance(bodies, list) and bodies and len(bodies) == len(set(bodies)), "exhibit", "invalid bodies")
    meshes, clips = robot.get("meshes"), robot.get("clips")
    require(isinstance(meshes, list) and meshes and isinstance(clips, dict) and clips
            and robot.get("defaultClip") in clips, "exhibit", "missing meshes/clips/defaultClip")
    triangles = 0
    for mesh in meshes:
        require(isinstance(mesh.get("color"), list) and len(mesh["color"]) == 4
                and all(type(v) in (int, float) and math.isfinite(v) for v in mesh["color"])
                and all(type(mesh.get(k)) in (int, float) and math.isfinite(mesh[k]) for k in ("metallic", "smoothness")), "exhibit", "invalid mesh material")
        require(mesh.get("body") in bodies, "exhibit", "mesh body missing")
        data = files.read(root + relative(mesh["resource"]))
        require(len(data) >= 16, "exhibit", "truncated RVM1 header")
        magic, version, vertices, count = struct.unpack_from("<4sIII", data)
        require(magic == b"RVM1" and version == 1 and vertices > 0 and count > 0 and count % 3 == 0
                and len(data) == 16 + vertices * 32 + count * 4, "exhibit", "invalid RVM1 layout")
        require(all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", data[16:16 + vertices * 32])), "exhibit", "non-finite mesh")
        require(all(i[0] < vertices for i in struct.iter_unpack("<I", data[16 + vertices * 32:])), "exhibit", "mesh index out of range")
        triangles += count // 3
    require(triangles <= 50000, "exhibit", f"triangle budget exceeded: {triangles} > 50000")
    for clip in clips.values():
        require(isinstance(clip.get("label"), str) and type(clip.get("loop")) is bool, "exhibit", "invalid clip label/loop")
        data = files.read(root + relative(clip["resource"]))
        require(len(data) >= 20, "exhibit", "truncated RMR1 header")
        magic, version, links, count, fps = struct.unpack_from("<4sIIIf", data)
        require(magic == b"RMR1" and version == 1 and links == len(bodies) and count > 0
                and math.isfinite(fps) and 0 < fps <= 1000
                and len(data) == 20 + count * (3 + links * 7) * 4, "exhibit", "invalid RMR1 layout")
        require(all(math.isfinite(v[0]) for v in struct.iter_unpack("<f", data[20:])), "exhibit", "non-finite clip")
        values = struct.unpack_from(f"<{count * (3 + links * 7)}f", data, 20)
        for frame in range(count):
            for link in range(links):
                offset = frame * (3 + links * 7) + 6 + link * 7
                norm = sum(v * v for v in values[offset:offset + 4])
                require(abs(norm - 1) <= .02, "exhibit", "clip quaternion is not normalized")


def robot_layout(files, entry):
    prefix = ASSETS + entry["root"]
    robot = files.json(prefix + "robot.json")
    require(robot.get("format") == "mujobots-robot" and robot.get("version") == 1
            and robot.get("id") == entry["id"] and robot.get("kind") == entry["kind"],
            "schema", "robot.json identity/format mismatch")
    require(isinstance(robot.get("name"), dict) and isinstance(robot.get("category"), str)
            and isinstance(robot.get("parameters"), dict), "schema", "robot metadata")
    relative(robot.get("mjcf"))
    files.read(prefix + robot["mjcf"])
    for key in ("width", "height"):
        require(type(robot.get(key)) in (int, float) and math.isfinite(robot[key]) and robot[key] > 0,
                "schema", f"robot {key}")
    capabilities = robot.get("capabilities", {})
    for key, length in (("walk", 4), ("head", 4), ("shotSpeed", 2)):
        if key != "walk" and key not in capabilities:
            continue
        values = capabilities.get(key)
        require(isinstance(values, list) and len(values) == length
                and all(type(v) in (int, float) and math.isfinite(v) for v in values),
                "schema", f"capability {key}")
    require(all(type(capabilities.get(key)) is bool for key in ("recovery", "dribble")),
            "schema", "recovery/dribble capabilities")
    walk = capabilities["walk"]
    head, shot = capabilities.get("head", [0] * 4), capabilities.get("shotSpeed", [0] * 2)
    require(walk[0] <= 0 <= walk[1] and walk[2] >= 0 and walk[3] >= 0
            and head[0] <= head[1] and head[2] <= head[3] and shot[0] <= shot[1],
            "schema", "ordered capability ranges")
    require(isinstance(robot.get("visual"), dict), "schema",
            f"live robot {entry['id']} requires visual data")
    visual = files.json(prefix + relative(robot["visual"].get("file")))
    require("materials" not in visual or isinstance(visual["materials"], dict),
            "schema", "visual materials must be an object")
    joint_profile = files.json(prefix + relative(robot["joints"]["profile"]))
    require(isinstance(joint_profile.get(robot["joints"]["names"]), list), "schema", "robot joints")
    from ._pack_supplements import supplements
    supplements(files, entry, robot)
    from ._official_football import validate as validate_football
    validate_football(files, entry, robot)
    if entry["kind"] == "policy":
        from ._policy_spec import validate_pack
        validate_pack(files, entry, robot)
        return
    from ._controller_kinds import validate
    validate(files, entry, robot)


def validate(path, *, ci=True, check_provenance=False, installed_ids=None, installed_packs=None, installed_assets=None):
    """Validate one directory/jar; shared sets let a caller check an installed set.

    Sets are updated only after successful validation. Runtime rules omit legal
    review, deny hashes and provenance digest verification.
    """
    files = Files(path)
    try:
        pointer = manifest_file(files)
        m = files.json(pointer)
        mod = files.json("fabric.mod.json") if "fabric.mod.json" in files.names else fabric_metadata(m, pointer)
        require(mod.get("schemaVersion") == 1 and isinstance(mod.get("id"), str)
                and isinstance(mod.get("depends", {}).get("mujobots"), str), "schema", "invalid Fabric pack metadata")
        require(re.fullmatch(r"[a-z][a-z0-9_-]{1,63}", mod["id"]), "schema", "invalid Fabric mod id")
        if "version" in mod:
            require(isinstance(mod["version"], str) and mod["version"], "schema", "invalid Fabric version")
        require(not any(n.endswith(".class") for n in files.names), "schema", "pack contains controller code")
        for nested in mod.get("jars", []):
            name = relative(nested["file"])
            with ZipFile(io.BytesIO(files.read(name))) as library:
                require("fabric.mod.json" in library.namelist(), "schema", f"nested library needs Fabric metadata: {name}")
        require(type(m.get("format")) is int and m["format"] == 1, "schema", "unsupported format")
        require(isinstance(m.get("id"), str) and re.fullmatch(r"[a-z][a-z0-9_]*", m["id"])
                and isinstance(m.get("version"), str) and m["version"]
                and isinstance(m.get("name"), dict) and isinstance(m["name"].get("en"), str)
                and m["name"]["en"], "schema", "invalid pack identity/version/name")
        for key in ("robots", "exhibits", "files"):
            require(isinstance(m.get(key), list), "schema", f"{key} must be an array")
        ids = set()
        for key in ("robots", "exhibits"):
            for e in m[key]:
                require(isinstance(e, dict) and isinstance(e.get("id"), str)
                        and re.fullmatch(r"[a-z][a-z0-9_]*", e["id"]), "schema", "invalid robot id")
                kind = e.get("kind")
                require(isinstance(kind, str) and (kind in ("exhibit", "policy")
                        or re.fullmatch(r"[a-z][a-z0-9_]*:[a-z][a-z0-9_]*", kind)), "schema", f"invalid kind {kind}")
                root = relative(e.get("root"))
                require(root.endswith("/") and root.startswith("exhibits/" if key == "exhibits" else "robots/"), "schema", "invalid asset root")
                require(kind != "exhibit" or root == f"exhibits/{e['id']}/", "schema", "exhibit root must match id")
                require(kind == "exhibit" if key == "exhibits" else kind != "exhibit", "schema", "kind in wrong array")
                require(kind == "exhibit" or root == f"robots/{e['id']}/", "schema", "robot root must match id")
                require(e["id"] not in ids and e["id"] not in (installed_ids or set()), "uniqueness", f"duplicate robot id {e['id']}")
                ids.add(e["id"])
                require(any(n.startswith(ASSETS + root) for n in files.names), "coverage", f"empty robot root {root}")
        require(m["id"] not in (installed_packs or set()), "uniqueness", f"duplicate pack id {m['id']}")
        require("LICENSE" in files.names and files.read("LICENSE").strip(), "licence", "missing pack LICENSE")
        rules = m["files"]
        allow = json.loads((DATA / "licenses.json").read_text())
        for rule in rules:
            require(isinstance(rule, dict) and all(isinstance(rule.get(k), str) and rule[k] for k in ("glob", "spdx", "holder", "notice")), "schema", "invalid files entry")
            relative(rule["glob"])
            notice = ASSETS + relative(rule["notice"])
            require(notice in files.names and files.read(notice).strip(), "licence", f"missing notice {rule['notice']}")
            if ci:
                spdx = rule["spdx"]
                require(spdx in allow["spdx"] or spdx in allow["reviewedLicenseRefs"], "licence", f"unapproved SPDX {spdx}")
                if spdx in allow["reviewedLicenseRefs"]:
                    require(hashlib.sha256(files.read(notice)).hexdigest() == allow["reviewedLicenseRefs"][spdx], "licence", f"unreviewed licence text {spdx}")
        for name in sorted(files.names):
            if name.startswith(ASSETS):
                hits = sum(glob_match(name[len(ASSETS):], r["glob"]) for r in rules)
                require(hits == 1, "coverage", f"{name}: {hits} matching files entries (expected 1)")
        for entry in m["robots"]:
            robot_layout(files, entry)
        for entry in m["exhibits"]:
            exhibit(files, entry)
        provenance = files.json(relative(m.get("provenance")))
        require(provenance.get("format") == 1 and isinstance(provenance.get("sources"), list)
                and isinstance(provenance.get("files"), dict), "provenance", "invalid provenance")
        require(provenance["sources"] and all(isinstance(s, dict) and all(isinstance(s.get(k), str) and s[k] for k in ("url", "revision"))
                and isinstance(s.get("transformations"), list) and s["transformations"] for s in provenance["sources"]), "provenance", "source needs URL, revision and transformations")
        if ci or check_provenance:
            expected = files.names - {m["provenance"], "META-INF/MANIFEST.MF"}
            require(set(provenance["files"]) == expected, "provenance", "every shipped file except provenance itself and JAR MANIFEST must have a digest")
            for name in expected:
                require(hashlib.sha256(files.read(name)).hexdigest() == provenance["files"][name], "provenance", f"SHA-256 mismatch: {name}")
        if ci:
            verify_restricted_files(files)
        asset_hashes = {name: hashlib.sha256(files.read(name)).hexdigest() for name in files.names if name.startswith(ASSETS)}
        if installed_assets is not None:
            for name, digest in asset_hashes.items():
                require(name not in installed_assets or installed_assets[name] == digest, "coverage", f"conflicting asset path {name}")
            installed_assets.update(asset_hashes)
        if installed_ids is not None:
            installed_ids.update(ids)
        if installed_packs is not None:
            installed_packs.add(m["id"])
        return {"id": m["id"], "robots": len(m["robots"]), "exhibits": len(m["exhibits"]), "files": len(files.names), "mode": "ci" if ci else "runtime"}
    except (KeyError, TypeError, AttributeError, IndexError, struct.error) as error:
        raise PackError(f"schema: malformed pack field: {error}") from error
    finally:
        files.close()


TOKEN_PATTERN = re.compile(rb"[A-Za-z0-9_.-]+")


def restriction_token_digest(token, policy):
    """Public, versioned domain separation; the salt is not a secret."""
    require(policy["tokenHashAlgorithm"] == "sha256", "restricted-content", "unsupported token hash algorithm")
    value = token.encode("utf-8") if isinstance(token, str) else token
    return hashlib.sha256(policy["tokenHashSalt"].encode("utf-8") + b"\0" + value.lower()).hexdigest()


def restriction_tokens(data):
    """Keep complete filenames and also recognize dotted/internal class names."""
    for match in TOKEN_PATTERN.finditer(data):
        token = match.group().lower()
        yield token
        if b"." in token:
            yield from token.split(b".")


def class_constant_strings(data):
    """Read CONSTANT_Utf8 entries without treating pool lengths/tags as text."""
    require(len(data) >= 10 and data[:4] == b"\xca\xfe\xba\xbe",
            "restricted-content", "invalid class-file header")
    count = struct.unpack_from(">H", data, 8)[0]
    offset, index = 10, 1
    widths = {3: 4, 4: 4, 5: 8, 6: 8, 7: 2, 8: 2, 9: 4, 10: 4,
              11: 4, 12: 4, 15: 3, 16: 2, 17: 4, 18: 4, 19: 2, 20: 2}
    while index < count:
        require(offset < len(data), "restricted-content", "truncated class constant pool")
        tag = data[offset]
        offset += 1
        if tag == 1:
            require(offset + 2 <= len(data), "restricted-content", "truncated class string length")
            size = struct.unpack_from(">H", data, offset)[0]
            offset += 2
            require(offset + size <= len(data), "restricted-content", "truncated class string")
            yield data[offset:offset + size]
        else:
            require(tag in widths, "restricted-content", "unknown class constant-pool tag")
            size = widths[tag]
            require(offset + size <= len(data), "restricted-content", "truncated class constant")
        offset += size
        index += 2 if tag in (5, 6) else 1
    require(index == count, "restricted-content", "invalid wide class constant")


def verify_restricted_files(files, prefix="", *, policy=None):
    if policy is None:
        policy = json.loads((DATA / "restricted-assets.json").read_text())
    deny = set(policy["sha256"])
    token_digests = set(policy.get("tokenSha256", []))
    seen = set()

    def check_tokens(data, full):
        for token in restriction_tokens(data):
            if token in seen:
                continue
            seen.add(token)
            require(restriction_token_digest(token, policy) not in token_digests,
                    "restricted-content", f"restricted token at {full}")

    def check(name, data):
        full = prefix + name
        require(hashlib.sha256(data).hexdigest() not in deny, "restricted-assets", f"restricted file at {full}")
        if token_digests:
            check_tokens(name.encode("utf-8"), full)
            # Universal Mach-O binaries share Java's magic, but not its version.
            java_header = (len(data) >= 8 and data.startswith(b"\xca\xfe\xba\xbe")
                           and struct.unpack_from(">H", data, 6)[0] >= 45)
            if java_header or name.lower().endswith(".class"):
                for value in class_constant_strings(data):
                    check_tokens(value, full)
                    # Descriptors can name a default-package class as LName;.
                    for descriptor in re.finditer(rb"L([A-Za-z0-9_./$-]+);", value):
                        check_tokens(descriptor.group(1), full)
            elif not name.lower().endswith((".jar", ".zip")):
                check_tokens(data, full)
        if name.lower().endswith((".jar", ".zip")):
            with ZipFile(io.BytesIO(data)) as nested:
                for entry in nested.infolist():
                    if not entry.is_dir():
                        check(full + "!/" + entry.filename, nested.read(entry))
    for name in sorted(files.names):
        check(name, files.read(name))


def main(argv=None):
    parser = argparse.ArgumentParser(prog="minepilot")
    command = parser.add_subparsers(dest="command", required=True)
    pack = command.add_parser("pack").add_subparsers(dest="action", required=True)
    validate_parser = pack.add_parser("validate")
    validate_parser.add_argument("path", type=Path, nargs="+")
    mode = validate_parser.add_mutually_exclusive_group()
    mode.add_argument("--runtime", action="store_true", help="Check the in-game rules")
    mode.add_argument("--ci", action="store_true", help="Check licence coverage, provenance and restricted hashes (default)")
    build_parser = pack.add_parser("build", help="Build a Fabric wrapper using only Python's standard library")
    build_parser.add_argument("path", type=Path)
    build_parser.add_argument("-o", "--output", required=True, type=Path)
    build_parser.add_argument("--version")
    build_parser.add_argument("--ci", action="store_true", help="Also check licence review and restricted hashes")
    supplements_parser = pack.add_parser("supplements", help="Inspect verified local candidate assets")
    supplements_parser.add_argument("path", type=Path)
    supplements_parser.add_argument("robot")
    from .policy import add_arguments, run_command
    add_arguments(command)
    from .champion.cli import add_arguments as champion_arguments
    champion_arguments(command)
    args = parser.parse_args(argv)
    try:
        if args.command == "champion":
            from .champion.cli import run_command as champion_command
            return champion_command(args)
        if args.command == "policy":
            return run_command(args)
        if args.action == "supplements":
            with open_pack(args.path) as robot_pack:
                print(json.dumps(robot_pack.supplements(args.robot), indent=2, sort_keys=True))
            return 0
        if args.action == "build":
            print(json.dumps(build_pack(args.path, args.output, version=args.version, ci=args.ci), sort_keys=True))
        else:
            ids, packs, assets = set(), set(), {}
            for path in args.path:
                print(json.dumps(validate(path, ci=not args.runtime, installed_ids=ids, installed_packs=packs, installed_assets=assets), sort_keys=True))
    except (PackError, OSError, BadZipFile, KeyError, TypeError, struct.error) as error:
        print(f"INVALID: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
