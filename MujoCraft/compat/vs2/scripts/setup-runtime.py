"""Install an isolated production Fabric ecosystem without changing third-party jars."""
from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import uuid
import time
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
KERNEL = ROOT.parents[1]
parser = argparse.ArgumentParser()
parser.add_argument("--download-only", action="store_true")
parser.add_argument("--run-tests", action="store_true")
parser.add_argument("--phase", choices=["create", "reload", "all"], default="all",
                    help="Acceptance phase; all runs separate create and reload JVM processes")
args = parser.parse_args()
lock = json.loads((ROOT / "versions.lock.json").read_text())
downloads = ROOT / ".runtime/downloads"
downloads.mkdir(parents=True, exist_ok=True)


def fetch(mod: dict) -> Path:
    target = downloads / mod["file"]
    if not target.is_file() or hashlib.sha512(target.read_bytes()).hexdigest() != mod["sha512"]:
        request = urllib.request.Request(mod["url"], headers={"User-Agent": "MuJoCraft VS2 development/0.1"})
        with urllib.request.urlopen(request, timeout=120) as response:
            data = response.read()
        if hashlib.sha512(data).hexdigest() != mod["sha512"]:
            raise RuntimeError(f"Published SHA-512 did not match {mod['file']}")
        target.write_bytes(data)
    print(f"Verified {mod['name']} {mod['version']}", flush=True)
    return target


selected = [mod for mod in lock["mods"] if args.run_tests or not mod.get("testing_only")]
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    mods = list(pool.map(fetch, selected))
if args.download_only:
    raise SystemExit(0)

environment = dict(os.environ)
environment["JAVA_HOME"] = os.environ["JAVA_HOME"]
subprocess.run([str(ROOT / "gradlew"), "build", "--console", "plain"], check=True, cwd=ROOT, env=environment)
runtime = ROOT / ".runtime/production-server"
runtime.mkdir(exist_ok=True)
(runtime / "mods").mkdir(exist_ok=True)
for mod in mods:
    shutil.copy2(mod, runtime / "mods" / mod.name)
artifact = ROOT / ("build/libs/mujocraft-vs-" + next(l.split("=",1)[1].strip() for l in (ROOT/"gradle.properties").read_text().splitlines() if l.startswith("mod_version=")) + ".jar")
shutil.copy2(artifact, runtime / "mods" / artifact.name)
launcher = runtime / "fabric-server-launch.jar"
if not launcher.is_file():
    request = urllib.request.Request(
        "https://meta.fabricmc.net/v2/versions/loader/1.20.1/0.17.2/1.1.0/server/jar",
        headers={"User-Agent": "MuJoCraft VS2 development/0.1"},
    )
    with urllib.request.urlopen(request, timeout=120) as response:
        launcher.write_bytes(response.read())
(runtime / "eula.txt").write_text("eula=true\n")
if not (runtime / "server.properties").exists():
    (runtime / "server.properties").write_text(
        "online-mode=false\nserver-ip=127.0.0.1\nlevel-name=vs-acceptance\nlevel-type=minecraft:flat\n"
        "spawn-protection=0\nview-distance=6\nsimulation-distance=6\n"
        "server-port=25576\nenable-query=false\nenable-rcon=false\n"
    )
# This directory belongs exclusively to the local development fixture. Migrate
# older generated properties too; normal user Minecraft instances are untouched.
properties = runtime / "server.properties"
lines = [line for line in properties.read_text().splitlines() if not line.startswith("server-ip=")]
properties.write_text("\n".join(lines + ["server-ip=127.0.0.1"]) + "\n")
java = Path(environment["JAVA_HOME"]) / "bin/java"
print("Prepared isolated production server:", runtime, flush=True)


def launch(phase: str | None) -> None:
    command = [str(java), "-Xmx2G"]
    report = None
    if phase:
        marker = ROOT / ".runtime/last-acceptance-world"
        if phase == "create":
            world_name = "vs-acceptance-" + uuid.uuid4().hex[:8]
            marker.write_text(world_name + "\n")
        else:
            if not marker.is_file():
                raise RuntimeError("Reload requires an earlier successful create phase")
            world_name = marker.read_text().strip()
            if not (runtime / "acceptance-create.json").is_file():
                raise RuntimeError("Missing create checkpoint; no persistence receipt can be checked")
        properties = runtime / "server.properties"
        lines = [line for line in properties.read_text().splitlines() if not line.startswith("level-name=")]
        properties.write_text("\n".join(lines + ["level-name=" + world_name]) + "\n")
        report = ROOT / f"build/reports/production-gametest-{phase}.xml"
        report.parent.mkdir(parents=True, exist_ok=True)
        command += ["-Dfabric-api.gametest", "-Dmujocraft.vs.acceptance=true",
                    f"-Dmujocraft.vs.phase={phase}", f"-Dfabric-api.gametest.report-file={report}"]
    command += ["-jar", str(launcher), "nogui"]
    manifest = {"command": command, "directory": str(runtime), "phase": phase}
    (runtime / "launch.json").write_text(json.dumps(manifest, indent=2) + "\n")
    started = time.time_ns()
    exit_code = subprocess.call(command, cwd=runtime)
    if exit_code:
        raise SystemExit(exit_code)
    if not phase:
        return
    receipt_path = runtime / f"acceptance-{phase}.json"
    if not receipt_path.is_file() or receipt_path.stat().st_mtime_ns < started:
        raise RuntimeError(f"No fresh {phase} acceptance receipt from this JVM")
    receipt = json.loads(receipt_path.read_text())
    if receipt.get("status") != "passed" or receipt.get("phase") != phase:
        raise RuntimeError(f"Acceptance {phase} did not pass: {receipt}")
    if not report.is_file() or report.stat().st_mtime_ns < started:
        raise RuntimeError("No fresh real-server GameTest report")
    tests = ET.parse(report).getroot()
    if list(tests.iter("failure")) or list(tests.iter("error")) or not list(tests.iter("testcase")):
        raise RuntimeError("Real production ecosystem GameTests did not pass")
    print(f"Verified {phase}: ship={receipt['shipId']}, native steps={receipt['physicsSteps']}, world={receipt['worldPath']}", flush=True)


if args.run_tests:
    phases = ["create", "reload"] if args.phase == "all" else [args.phase]
    for selected_phase in phases:
        launch(selected_phase)
else:
    # Preparing normal play does not start or modify a saved world.
    command = [str(java), "-Xmx2G", "-jar", str(launcher), "nogui"]
    (runtime / "launch.json").write_text(json.dumps({"command": command, "directory": str(runtime)}, indent=2) + "\n")
