"""Prepare and launch an isolated, offline Minecraft 1.20.1 Fabric client for the pinned VS2 modpack.

Everything lives under compat/vs2/.runtime/client/. The user's normal .minecraft folder,
Launcher profiles and accounts are never read or written; the session is an offline
development session (access token "0").

Every downloaded file is verified before use:
  * Mojang version JSON: SHA-1 pinned in versions.lock.json
  * client jar, libraries, asset index, asset objects: SHA-1 listed in that version JSON
  * Fabric loader libraries: SHA-1 pinned in versions.lock.json
  * mods: SHA-512 pinned in versions.lock.json (via setup-runtime.py --download-only)
"""
from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KERNEL = ROOT.parents[1]
RUNTIME = ROOT / ".runtime/client"
CACHE = RUNTIME / "cache"
GAME = RUNTIME / "game"
JAVA_HOME = Path(os.environ["JAVA_HOME"])
ARTIFACT = ROOT / ("build/libs/mujocraft-vs-" + next(l.split("=",1)[1].strip() for l in (ROOT/"gradle.properties").read_text().splitlines() if l.startswith("mod_version=")) + ".jar")
LOOM_ASSETS = Path.home() / ".gradle/caches/fabric-loom/assets/objects"  # read-only reuse, hash-checked
AGENT = {"User-Agent": "MuJoCraft VS2 development/0.1"}
DEFAULT_OPTIONS = {
    # Skip first-launch onboarding so the window goes straight to the world.
    "onboardAccessibility": "false", "skipMultiplayerWarning": "true", "tutorialStep": "none",
    "pauseOnLostFocus": "false", "renderDistance": "8", "simulationDistance": "8", "maxFps": "60",
    "enableVsync": "false", "guiScale": "2", "narrator": "0", "joinedFirstServer": "true",
}


def sha1(path: Path) -> str:
    digest = hashlib.sha1()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def fetch(url: str, target: Path, expected_sha1: str, mirror: Path | None = None) -> Path:
    """Download (or reuse) a file and refuse it unless its SHA-1 matches the pin."""
    if target.is_file() and sha1(target) == expected_sha1:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    if mirror is not None and mirror.is_file() and sha1(mirror) == expected_sha1:
        shutil.copy2(mirror, target)
        return target
    partial = target.with_suffix(target.suffix + ".part")
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=120) as response:
        partial.write_bytes(response.read())
    actual = sha1(partial)
    if actual != expected_sha1:
        partial.unlink()
        raise RuntimeError(f"SHA-1 mismatch for {url}: {actual} != {expected_sha1}")
    partial.replace(target)
    return target


def allowed(rules: list | None) -> bool:
    """Mojang library rules for this host (macOS; arch-specific natives are selected by LWJGL itself)."""
    if not rules:
        return True
    verdict = False
    for rule in rules:
        os_rule = rule.get("os", {})
        if "name" in os_rule and os_rule["name"] != "osx":
            continue
        if os_rule.get("arch") == "x86" or "features" in rule:
            continue
        verdict = rule["action"] == "allow"
    return verdict


def maven_path(coordinate: str) -> str:
    group, artifact, version = coordinate.split(":")[:3]
    return f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.jar"


def prepare(lock: dict) -> tuple[list[Path], dict]:
    pins = lock["client"]
    version_json = fetch(pins["minecraft_version_json"]["url"], CACHE / "versions/1.20.1.json",
                         pins["minecraft_version_json"]["sha1"])
    version = json.loads(version_json.read_text())
    client = version["downloads"]["client"]
    jobs = [(client["url"], CACHE / "versions/1.20.1-client.jar", client["sha1"], None)]
    classpath_libs = []
    for library in version["libraries"]:
        artifact = library.get("downloads", {}).get("artifact")
        if artifact and allowed(library.get("rules")):
            target = CACHE / "libraries" / artifact["path"]
            jobs.append((artifact["url"], target, artifact["sha1"], None))
            classpath_libs.append(target)
    fabric_libs = []
    for library in pins["fabric_libraries"]:
        path = maven_path(library["name"])
        target = CACHE / "libraries" / path
        jobs.append((library["url"] + path, target, library["sha1"], None))
        fabric_libs.append(target)
    index_pin = version["assetIndex"]
    index_path = fetch(index_pin["url"], CACHE / f"assets/indexes/{index_pin['id']}.json", index_pin["sha1"])
    for entry in json.loads(index_path.read_text())["objects"].values():
        digest = entry["hash"]
        relative = f"{digest[:2]}/{digest}"
        jobs.append((f"https://resources.download.minecraft.net/{relative}", CACHE / "assets/objects" / relative,
                     digest, LOOM_ASSETS / relative))
    print(f"Verifying {len(jobs)} pinned client files (first run downloads ~700 MB)...", flush=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        for future in concurrent.futures.as_completed([pool.submit(fetch, *job) for job in jobs]):
            future.result()
    # Fabric's libraries precede Minecraft's; the game jar goes last, as in the official profile.
    return fabric_libs + classpath_libs + [CACHE / "versions/1.20.1-client.jar"], version


def install_mods(lock: dict) -> None:
    mods = GAME / "mods"
    mods.mkdir(parents=True, exist_ok=True)
    wanted = {mod["file"] for mod in lock["mods"] if not mod.get("testing_only")} | {ARTIFACT.name}
    for stale in mods.glob("*.jar"):
        if stale.name not in wanted:
            stale.unlink()  # only this isolated instance's mods folder
    for mod in lock["mods"]:
        if mod.get("testing_only"):
            continue
        source = ROOT / ".runtime/downloads" / mod["file"]
        if hashlib.sha512(source.read_bytes()).hexdigest() != mod["sha512"]:
            raise RuntimeError(f"Pinned mod changed on disk: {source}")
        shutil.copy2(source, mods / mod["file"])
    shutil.copy2(ARTIFACT, mods / ARTIFACT.name)


def seed_options() -> None:
    options = GAME / "options.txt"
    existing = {}
    if options.is_file():
        for line in options.read_text().splitlines():
            key, _, value = line.partition(":")
            existing[key] = value
    for key, value in DEFAULT_OPTIONS.items():
        existing.setdefault(key, value)
    options.write_text("".join(f"{key}:{value}\n" for key, value in existing.items()))


def offline_uuid(name: str) -> str:
    """Same as Java UUID.nameUUIDFromBytes("OfflinePlayer:" + name), used by offline servers."""
    raw = bytearray(hashlib.md5(f"OfflinePlayer:{name}".encode()).digest())
    raw[6] = (raw[6] & 0x0F) | 0x30
    raw[8] = (raw[8] & 0x3F) | 0x80
    h = raw.hex()
    return f"{h[:8]}-{h[8:12]}-{h[12:16]}-{h[16:20]}-{h[20:]}"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--no-build", action="store_true", help="Use the existing build/libs jar")
    parser.add_argument("--prepare-only", action="store_true", help="Verify/download and write launch.json only")
    parser.add_argument("--world", default="MujoCraft VS2 Demo", help="Isolated save name (created if missing)")
    parser.add_argument("--fresh-world", action="store_true", help="Delete that isolated save first")
    parser.add_argument("--username", default="MujoCraftDev")
    parser.add_argument("--demo", action="store_true", help="Run /mujocraft_vs demo once the world has loaded")
    parser.add_argument("--capture", action="store_true",
                        help="Scripted verification: build the demo, save framebuffer screenshots and quit")
    parser.add_argument("--no-interpolation", action="store_true",
                        help="Disable Block Display interpolation (A/B comparison of display smoothness)")
    args = parser.parse_args()
    if args.capture:
        args.fresh_world = True  # the scripted capture always builds its scenes in a new isolated save

    lock = json.loads((ROOT / "versions.lock.json").read_text())
    environment = dict(os.environ, JAVA_HOME=str(JAVA_HOME))
    subprocess.run([sys.executable, str(ROOT / "scripts/setup-runtime.py"), "--download-only"], check=True, env=environment)
    if not args.no_build:
        subprocess.run([str(ROOT / "gradlew"), "build", "--console", "plain"], check=True, cwd=ROOT, env=environment)
    if not ARTIFACT.is_file():
        raise SystemExit(f"Missing module jar {ARTIFACT}; run without --no-build")
    classpath, version = prepare(lock)
    install_mods(lock)
    seed_options()
    if args.fresh_world:
        save = (GAME / "saves" / args.world).resolve()
        if save.parent != (GAME / "saves").resolve():
            raise SystemExit("Refusing to delete a path outside the isolated saves folder")
        shutil.rmtree(save, ignore_errors=True)

    natives = RUNTIME / "natives"
    natives.mkdir(parents=True, exist_ok=True)
    jvm = [str(JAVA_HOME / "bin/java"), "-XstartOnFirstThread", "-Xmx4G",
           f"-Djava.library.path={natives}", f"-Djna.tmpdir={natives}",
           f"-Dorg.lwjgl.system.SharedLibraryExtractPath={natives}", f"-Dio.netty.native.workdir={natives}",
           "-Dminecraft.launcher.brand=mujocraft-vs2-dev", "-Dminecraft.launcher.version=0.1",
           "-DFabricMcEmu= net.minecraft.client.main.Main ",
           f"-Dmujocraft.vs.demoWorld={args.world}"]
    if args.demo or args.capture:
        jvm.append("-Dmujocraft.vs.autoDemo=true")
    if args.capture:
        jvm.append("-Dmujocraft.vs.clientCapture=true")
    if args.no_interpolation:
        jvm.append("-Dmujocraft.vs.displayInterpolation=false")
    game_args = ["--username", args.username, "--version", lock["client"]["fabric_profile_id"],
                 "--gameDir", str(GAME), "--assetsDir", str(CACHE / "assets"),
                 "--assetIndex", version["assetIndex"]["id"], "--uuid", offline_uuid(args.username),
                 "--accessToken", "0", "--userType", "legacy", "--versionType", "release",
                 "--width", "1280", "--height", "720"]
    command = jvm + ["-cp", os.pathsep.join(map(str, classpath)), lock["client"]["fabric_main_class"]] + game_args
    (RUNTIME / "launch.json").write_text(json.dumps({"command": command, "directory": str(GAME)}, indent=2) + "\n")
    print(f"Prepared isolated client: {GAME}", flush=True)
    if args.prepare_only:
        return 0
    started = time.time_ns()
    exit_code = subprocess.call(command, cwd=GAME, env=environment)
    if args.capture:
        return collect_capture(started, exit_code)
    return exit_code


def collect_capture(started: int, exit_code: int) -> int:
    receipt_path = GAME / "client-capture.json"
    if exit_code or not receipt_path.is_file() or receipt_path.stat().st_mtime_ns < started:
        print("Client capture failed: no fresh receipt", file=sys.stderr)
        return exit_code or 1
    receipt = json.loads(receipt_path.read_text())
    if receipt.get("status") != "passed":
        print(f"Client capture failed: {receipt}", file=sys.stderr)
        return 1
    evidence = ROOT / "evidence/client"
    evidence.mkdir(parents=True, exist_ok=True)
    for name in receipt["screenshots"]:
        source = GAME / "screenshots" / name
        if source.stat().st_mtime_ns < started or source.read_bytes()[:8] != b"\x89PNG\r\n\x1a\n":
            raise SystemExit(f"Stale or invalid screenshot {source}")
        shutil.copy2(source, evidence / name)
    shutil.copy2(receipt_path, evidence / receipt_path.name)
    shutil.copy2(GAME / "logs/latest.log", evidence / "client-latest.log")
    print(f"Client capture passed; {len(receipt['screenshots'])} screenshots copied to {evidence}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
