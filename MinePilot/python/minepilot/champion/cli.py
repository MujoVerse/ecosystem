"""Champion CLI and a hash-pinned MIT example installer."""
from __future__ import annotations

import asyncio
import hashlib
import io
import json
from pathlib import Path
import sys
import urllib.request
from zipfile import ZipFile


def install_example(destination):
    manifest = json.loads(Path(__file__).with_name("example.json").read_text(encoding="utf-8"))
    root = Path(destination)
    local = Path(__file__).resolve().parents[3] / "examples" / "champion"
    archive = None
    if not (local / "agent.toml").exists():
        url = f"https://codeload.github.com/BoosterRobotics/sim-3v3-simple-framework/zip/{manifest['commit']}"
        archive = ZipFile(io.BytesIO(urllib.request.urlopen(url, timeout=60).read()))
    try:
        files = {}
        for name, digest in manifest["files"].items():
            data = archive.read(f"sim-3v3-simple-framework-{manifest['commit']}/{name}") if archive else (local / name).read_bytes()
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f"Pinned example hash mismatch: {name}")
            target = root / name
            if target.exists() and target.read_bytes() != data:
                raise ValueError(f"Example destination contains modified file: {target}")
            files[name] = data
        for name, data in files.items():
            target = root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(data)
        (root / "PROVENANCE.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    finally:
        if archive:
            archive.close()
    return root


def add_arguments(commands):
    champion = commands.add_parser("champion", help="Run soccer_sim-style 3v3 strategies through MinePilot")
    actions = champion.add_subparsers(dest="action", required=True)
    example = actions.add_parser("example", help="Install the pinned, unchanged MIT example")
    example.add_argument("--output", "-o", type=Path, default=Path("champion-example"))
    run = actions.add_parser("run")
    run.add_argument("--team", type=int, choices=(0, 1), required=True)
    run.add_argument("--robots", required=True, help="Comma-separated UUIDs, names or repeated installed type IDs, in player order")
    run.add_argument("--bridge-file", type=Path)
    run.add_argument("--dimension")
    run.add_argument("--until-half", action="store_true", help="Stop when the current official half finishes")
    run.add_argument("--metrics", type=Path)
    run.add_argument("agent_dir", type=Path)


def run_command(args):
    if args.action == "example":
        print(install_example(args.output))
        return 0
    from .launcher import run_agent
    from ..client import BridgeError
    selectors = [s.strip() for s in args.robots.split(",") if s.strip()]
    if not selectors:
        raise ValueError("--robots must select at least one team robot")
    try:
        metrics = asyncio.run(run_agent(args.agent_dir, team=args.team, selectors=selectors,
            bridge_file=args.bridge_file, dimension=args.dimension, until_half=args.until_half, metrics_file=args.metrics))
        print(json.dumps({k: v for k, v in metrics.items() if k != "final_frame"}, sort_keys=True))
        return 0
    except KeyboardInterrupt:
        return 130
    except (BridgeError, ConnectionError, TimeoutError, OSError, ValueError) as error:
        print(f"Champion: {error}", file=sys.stderr)
        return 1
