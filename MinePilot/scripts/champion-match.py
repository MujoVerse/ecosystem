#!/usr/bin/env python3
"""Run the pinned unchanged example for a complete official half in an isolated server.

Prepare once with ./gradlew prepareChampionLaunch --no-daemon --max-workers=1.
Only the existing bridge controls the Champion seats. No client is launched.
"""
from __future__ import annotations

import argparse
import asyncio
import json
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "python"))
from minepilot.champion.launcher import run_agent


def disk_guard():
    subprocess.run(["df", "-h", str(ROOT)], check=True)
    if shutil.disk_usage(ROOT).free < 3_000_000_000:
        raise RuntimeError("Disk guard: below 3 GB; stop the server and preserve the report")


def disk_guard_quiet():
    if shutil.disk_usage(ROOT).free < 3_000_000_000:
        raise RuntimeError("Disk guard: below 3 GB; stop the server and preserve the report")


async def match(args):
    disk_guard()
    launch = json.loads((ROOT / ".tools/champion-server-launch.json").read_text())
    manifest = json.loads((ROOT / "examples/champion/PROVENANCE.json").read_text())
    for name,digest in manifest["files"].items():
        if hashlib.sha256((ROOT / "examples/champion" / name).read_bytes()).hexdigest()!=digest:
            raise ValueError(f"The pinned example was modified: {name}")
    scratch = args.scratch.resolve()
    if scratch.exists():
        raise ValueError(f"Use a fresh scratch directory: {scratch}")
    scratch.mkdir(parents=True)
    prefix = args.output.resolve()
    prefix.parent.mkdir(parents=True, exist_ok=True)
    command = [v for v in launch["command"] if not v.startswith(("-Xmx", "-Xms", "-Dminepilot.bridgeFixture=", "-Dminepilot.championFixture="))]
    command[1:1] = ["-Xmx1536m", "-XX:MaxDirectMemorySize=256m", "-XX:ActiveProcessorCount=4", f"-Dminepilot.championFixture={args.opponent}", f"-Dminepilot.championRoster={args.roster}"]
    if args.profile:
        command.insert(1, f"-XX:StartFlightRecording=filename={prefix}.jfr,settings=profile,dumponexit=true,maxsize=128m")
        command.insert(1, "-Dmujocraft.profileTicks=true")
    command.insert(1, f"-Dmujocraft.failureDump={prefix}-native-failure")
    # Ordinary dedicated server, isolated world, no LAN authentication or online session needed.
    (scratch / "eula.txt").write_text("eula=true\n")
    (scratch / "server.properties").write_text("server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\nlevel-type=minecraft:flat\nspawn-protection=0\nview-distance=5\nsimulation-distance=5\nmax-tick-time=-1\n")
    (prefix.with_suffix(".launch.json")).write_text(json.dumps({"command": command, "directory": str(scratch)}, indent=2) + "\n")
    started = time.monotonic()
    process = None
    tasks = []
    stop = asyncio.Event()
    result = {"opponent": args.opponent, "roster": args.roster, "configured_half_seconds": 600, "completed_half": False,
              "example_commit": manifest["commit"], "unchanged_example_files": len(manifest["files"])}
    try:
        with prefix.with_suffix(".server.log").open("w") as log:
            process = subprocess.Popen(command, cwd=scratch, stdout=log, stderr=subprocess.STDOUT)
            ready_path = scratch / "minepilot/champion-ready.json"
            while not ready_path.exists():
                disk_guard_quiet()
                if process.poll() is not None:
                    raise RuntimeError(f"Headless server exited before fixture readiness: {process.returncode}")
                await asyncio.sleep(1)
            initial = json.loads(ready_path.read_text())
            expected_types = (["booster_t1", "booster_k1", "booster_t1", "booster_k1", "booster_t1", "booster_k1"]
                              if args.roster == "t1-k1" else
                              ["booster_t1", "booster_k1", "booster_t1", "booster_k1", "t2", "g1"]
                              if args.roster == "mixed" else ["booster_k1"] * 6)
            if [p["type"] for p in initial["players"]] != expected_types:
                raise RuntimeError("Fixture roster differs from the requested installed robots")
            result["observed_initial_seconds_remaining"] = initial["game"]["secsRemaining"]
            if initial["game"]["secsRemaining"] != 600:
                raise RuntimeError("Fixture does not have the required 600-second configured half")
            result["initial_native_step"] = initial["native_step"]
            bridge_file = scratch / "minepilot/bridge.json"
            for team in range(1 if args.opponent == "builtin" else 2):
                ready = asyncio.Event()
                task = asyncio.create_task(run_agent(ROOT / "examples/champion", team=team,
                    selectors=expected_types[team*3:(team+1)*3], bridge_file=bridge_file, until_half=True, stop_event=stop,
                    metrics_file=Path(str(prefix) + f".team{team}.json"), ready_event=ready))
                tasks.append(task)
                waiter = asyncio.create_task(ready.wait())
                done, _ = await asyncio.wait((task, waiter), return_when=asyncio.FIRST_COMPLETED)
                if task in done:
                    waiter.cancel()
                    await task
                    raise RuntimeError("Agent ended before readiness")
                await waiter
            next_progress = time.monotonic()
            live_path = scratch / "minepilot/champion-live.json"
            while not all(task.done() for task in tasks):
                disk_guard_quiet()
                if process.poll() is not None:
                    raise RuntimeError(f"Server exited during the half: {process.returncode}")
                for task in tasks:
                    if task.done() and task.exception() is not None:
                        raise task.exception()
                if time.monotonic() >= next_progress:
                    if live_path.exists():
                        try:
                            live = json.loads(live_path.read_text())
                            print(json.dumps({"state": live["monitor_state"], "seconds_remaining": live["monitor_seconds_remaining"],
                                "goals": [live["monitor_home_goals"], live["monitor_away_goals"]],
                                "touches": [p["ball_touches"] for p in live["players"]],
                                "falls": [p["falls"] for p in live["players"]],
                                "pickups": [p["pickups"] for p in live["players"]]}), flush=True)
                        except json.JSONDecodeError:
                            pass  # Reader raced the fixture's next write; the next sample is sufficient.
                    next_progress = time.monotonic() + 30
                await asyncio.sleep(1)
            metrics = await asyncio.gather(*tasks)
            final = max((m["final_frame"] for m in metrics), key=lambda f: f["native_step"])
            official_half = all(m["final_frame"]["game"]["state"] == "FINISHED" and m["final_frame"]["game"]["secsRemaining"] <= 0 for m in metrics)
            strategy_ok = all(m["strategy_tick_errors"] == 0 and m["strategy_ticks"] > 0 for m in metrics)
            result.update(completed_half=official_half, official_half_completed=official_half,
                          strategy_error_free=strategy_ok, strict_gate_passed=official_half and strategy_ok and all(m["command_errors"] == 0 for m in metrics),
                          native_elapsed_seconds=(final["native_step"]-initial["native_step"])*.002,
                          goals=[next(t["score"] for t in final["game"]["teams"] if t["teamNumber"] == team) for team in (1, 2)],
                          ball_touches=[p["ball_touches"] for p in final["players"]],
                          falls=[p["falls"] for p in final["players"]],
                          pickups=[p["pickups"] for p in final["players"]],
                          fallen_seconds=[p["fallen_seconds"] for p in final["players"]], final_frame=final,
                          bridge_teams=[{k:v for k,v in m.items() if k!="final_frame"} for m in metrics])
            commands = sum(m["commands"] for m in metrics)
            result["average_command_latency_ms"] = sum(m["command_latency_ms_sum"] for m in metrics)/max(1, commands)
            result["dropped_observation_frames"] = sum(m["queue_drops"]+m["sequence_gaps"] for m in metrics)
            result["commands"] = commands
            if not result["completed_half"]:
                raise RuntimeError("Official configured half did not finish; inspect the receipt metrics")
    except BaseException as error:
        result["error"] = f"{type(error).__name__}: {error}"
        raise
    finally:
        stop.set()
        for task in tasks:
            if not task.done():
                task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
        if process is not None and process.poll() is None:
            (scratch / "minepilot").mkdir(exist_ok=True)
            (scratch / "minepilot/fixture.stop").touch()
            try:
                await asyncio.to_thread(process.wait, 45)
            except subprocess.TimeoutExpired:
                process.terminate()
                try:
                    await asyncio.to_thread(process.wait, 10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    await asyncio.to_thread(process.wait)
        result["java_exit_code"] = None if process is None else process.returncode
        result["wall_seconds"] = round(time.monotonic()-started, 3)
        for name in ("ready.json", "live.json", "ticks.json", "trace.jsonl"):
            snapshot = scratch / f"minepilot/champion-{name}"
            if snapshot.exists():
                shutil.copyfile(snapshot, Path(str(prefix) + f"-{name}"))
                if name == "ticks.json":
                    result["server_tick_time"] = json.loads(snapshot.read_text())
        prefix.with_suffix(".json").write_text(json.dumps(result, indent=2) + "\n")
        print(json.dumps({k:v for k,v in result.items() if k not in ("final_frame", "bridge_teams")}), flush=True)
        if not args.keep_scratch:
            shutil.rmtree(scratch)
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--opponent", choices=("builtin", "champion"), required=True)
    parser.add_argument("--roster", choices=("mixed", "k1", "t1-k1"), default="mixed", help="T2/G1/K1 opponents, K1-only, or both teams mixing T1/K1")
    parser.add_argument("--scratch", type=Path, required=True, help="Fresh isolated server directory")
    parser.add_argument("--output", type=Path, required=True, help="Receipt/log prefix")
    parser.add_argument("--keep-scratch", action="store_true")
    parser.add_argument("--profile", action="store_true", help="Capture a bounded JFR CPU/allocation profile for this actual half")
    asyncio.run(match(parser.parse_args()))
