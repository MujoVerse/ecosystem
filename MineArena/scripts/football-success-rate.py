#!/usr/bin/env python3
"""Measure an opt-in football scenario. Misses are statistics, not a gate.

Each trial gets a fresh world, compiled-class snapshot, JSON receipt and XML.
No physics, controller parameters, numerical assertions or scenario limits change.
Use --reuse-classes only while the selected checkout's build outputs stay fixed.
"""
import argparse
from datetime import datetime, timezone
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]


def ball_skill_provider_mods(paths):
    """Preflight entrypoint declarations; runtime robot capability remains authoritative."""
    providers = set()
    for item in paths:
        path = Path(item)
        if path.is_dir():
            metadata = path / 'fabric.mod.json'
            if not metadata.is_file():
                continue
            mod = json.loads(metadata.read_text())
        elif path.is_file() and path.suffix.lower() == '.jar':
            with ZipFile(path) as archive:
                if 'fabric.mod.json' not in archive.namelist():
                    continue
                mod = json.loads(archive.read('fabric.mod.json'))
        else:
            continue
        if mod.get('entrypoints', {}).get('mujobots:ball_skill'):
            providers.add(mod['id'])
    return providers


def trial(run, original, heap, scenario='t2-corner', reuse_classes=False, discard_world=False):
    run.mkdir(parents=True, exist_ok=False)
    g1 = scenario == 'g1-dribble'
    entrypoint = 'dev.minearena.testing.G1FootballGameTests' if g1 else 'dev.minearena.testing.FootballGameTests'
    test_name = 'oneg1dribblesthreemetresthenscoresthroughphysicalcontacts' if g1 else 'cornertomidfieldballandoppositegoal'
    command = [v for v in original['command'] if not v.startswith(('-Xmx', '-Xms', '-XX:MaxDirectMemorySize=', '-XX:ActiveProcessorCount=', '-Dfabric-api.gametest.report-file=', '-Dminearena.footballGametest=', '-Dminearena.g1FootballGametest='))]
    command[1:1] = [f'-Xmx{heap}m', '-XX:MaxDirectMemorySize=256m', '-XX:ActiveProcessorCount=2',
                    '-Dminearena.g1FootballGametest=true' if g1 else '-Dminearena.footballGametest=true',
                    '-Dfabric-api.gametest.report-file=' + str(run / 'gametest.xml')]
    cp = command.index('-cp') + 1
    paths = command[cp].split(os.pathsep)
    replacements = {}
    mods = set()
    pack_mods = set()
    for index, item in enumerate(paths):
        source = Path(item)
        if not reuse_classes and source.is_dir() and '/build/classes/' in item:
            target = run / 'classes' / str(index)
            shutil.copytree(source, target)
            replacements[item] = str(target)
            continue
        manifest = source / 'fabric.mod.json'
        if not source.is_dir() or not manifest.is_file():
            continue
        mod = json.loads(manifest.read_text())
        if mod['id'].startswith('mujobots_'):
            pack_mods.add(mod['id'])
        if mod['id'] not in ('minearena', 'mujocraft', 'mujobots', 'minepilot'):
            continue
        mods.add(mod['id'])
        target = run / 'resources' / mod['id']
        target.mkdir(parents=True)
        for child in source.iterdir():
            if child.name != 'fabric.mod.json':
                (target / child.name).symlink_to(child.resolve(), target_is_directory=child.is_dir())
        entries = mod.setdefault('entrypoints', {})
        if mod['id'] == 'minearena':
            entries['fabric-gametest'] = [entrypoint]
        else:
            entries.pop('fabric-gametest', None)
        (target / 'fabric.mod.json').write_text(json.dumps(mod, indent=2) + '\n')
        replacements[item] = str(target)
    if not {'minearena', 'mujobots', 'mujocraft'} <= mods:
        raise ValueError(f'Expected the actual three development mods, found {mods}')
    command[cp] = os.pathsep.join(replacements.get(path, path) for path in paths)
    for index, value in enumerate(command):
        if value.startswith('-Dfabric.dli.config='):
            config = Path(value.split('=', 1)[1]).read_text()
            for old, new in replacements.items():
                config = config.replace(old, new)
            (run / 'launch.cfg').write_text(config)
            command[index] = '-Dfabric.dli.config=' + str(run / 'launch.cfg')
        elif value.startswith('-Dfabric.classPathGroups='):
            for old, new in replacements.items():
                value = value.replace(old, new)
            command[index] = value
    (run / 'eula.txt').write_text('eula=true\n')
    (run / 'launch.json').write_text(json.dumps({'command': command, 'directory': str(run)}, indent=2) + '\n')
    started = time.monotonic()
    with (run / 'server.log').open('w') as output:
        result = subprocess.run(command, cwd=run, stdout=output, stderr=subprocess.STDOUT)
    outcome = {'run': run.name, 'scenario': scenario, 'javaExitCode': result.returncode, 'wallSeconds': round(time.monotonic() - started, 3), 'simulationSeconds': None, 'outcome': 'error', 'installedPackMods': sorted(pack_mods)}
    try:
        report = ET.parse(run / 'gametest.xml').getroot()
        cases = list(report.iter('testcase'))
        if len(cases) != 1 or test_name not in cases[0].get('name', '').lower():
            raise ValueError('Expected exactly one intended football test')
        receipt_path = run / ('g1-football-gametest.json' if g1 else 'football-gametest.json')
        if not receipt_path.is_file() and g1:
            attempts = list((run / '.minearena').glob('*football/*/attempt.json'))
            if len(attempts) != 1:
                raise ValueError(f'Expected one G1 attempt receipt, found {len(attempts)}')
            receipt_path = attempts[0]
        receipt = json.loads(receipt_path.read_text())
        outcome.update(simulationSeconds=receipt['elapsedSeconds'], runId=receipt['runId'], state=receipt['state'], failureReason=receipt.get('failureReason', ''))
        if g1:
            outcome['controlledDribbleAdvanceMetres'] = receipt['controlledDribbleAdvanceMetres']
            outcome['bestNearbyAdvanceMetres'] = receipt['bestNearbyAdvanceMetres']
        (run / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        failures = list(report.iter('failure')) + list(report.iter('error'))
        if not failures and not list(report.iter('skipped')) and result.returncode == 0 and receipt.get('state') == 'GOAL':
            if not receipt.get('genuineFootContactAfterShoot') or not receipt.get('goalCrossing'):
                raise ValueError('Goal lacks physical-contact/crossing evidence')
            outcome['outcome'] = 'goal'
        elif receipt.get('failureReason') == 'TIMEOUT' or any(re.search(r"(?:timed? out|timeout|did(?:n't| not) (?:succeed|complete)(?: or fail)? within)", ET.tostring(f, encoding='unicode'), re.I) for f in failures):
            outcome['outcome'] = 'timeout'
        else:
            outcome['error'] = 'Scenario failed without a goal/timeout: ' + str(receipt.get('failureReason'))
    except (OSError, ValueError, KeyError, ET.ParseError) as error:
        outcome['error'] = str(error)
    (run / 'outcome.json').write_text(json.dumps(outcome, indent=2) + '\n')
    if discard_world:
        shutil.rmtree(run / 'world', ignore_errors=True)
    return outcome


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('-n', '--runs', type=int, default=6)
    p.add_argument('--output', type=Path, default=ROOT / '.runtime/football-statistics' / datetime.now().strftime('%Y%m%d_%H%M%S'))
    p.add_argument('--skip-build', action='store_true', help='Use an already prepared current launch descriptor')
    p.add_argument('--launch', type=Path, help='Use this prepared launch descriptor (implies --skip-build)')
    p.add_argument('--scenario', choices=('t2-corner', 'g1-dribble'), default='t2-corner')
    p.add_argument('--reuse-classes', action='store_true', help='Do not copy build outputs; do not rebuild the selected checkout during trials')
    p.add_argument('--discard-world', action='store_true', help='Delete each generated trial world after retaining its receipts and XML')
    p.add_argument('--dev-packs', type=Path, help='Local pack folder used by the development launcher')
    p.add_argument('--check-capability', action='store_true', help='Report provider entrypoint declarations without running trials')
    p.add_argument('--heap-mib', type=int, default=1024)
    args = p.parse_args()
    if args.runs < 1:
        p.error('runs must be positive')
    if not args.skip_build and not args.launch:
        command = ['./gradlew', ':prepareFootballLaunch', '--no-daemon', '--max-workers=1']
        if args.dev_packs:
            command.append('-Pmujobots.devPacks=' + str(args.dev_packs.resolve()))
        subprocess.run(command, cwd=ROOT, check=True)
    original = json.loads((args.launch or ROOT / '.tools/football-server-launch.json').read_text())
    paths = original['command'][original['command'].index('-cp') + 1].split(os.pathsep)
    providers = ball_skill_provider_mods(paths)
    if args.check_capability:
        print(json.dumps({'ballSkillEntrypointDeclared': bool(providers), 'providerMods': sorted(providers)}))
        return 0
    if args.scenario == 't2-corner' and not providers:
        print('SKIP: no installed pack offers shooting')
        return 0
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    outcomes = []
    for number in range(1, args.runs + 1):
        outcome = trial(output / f'run-{number:02d}', original, args.heap_mib, args.scenario, args.reuse_classes, args.discard_world)
        outcomes.append(outcome)
        print(json.dumps(outcome), flush=True)
    summary = {'recordedAt': datetime.now(timezone.utc).isoformat(), 'runs': args.runs,
               'goals': sum(o['outcome'] == 'goal' for o in outcomes), 'timeouts': sum(o['outcome'] == 'timeout' for o in outcomes),
               'errors': sum(o['outcome'] == 'error' for o in outcomes), 'trials': outcomes,
               'meaning': 'Descriptive statistic of this unchanged stochastic fixture; not a build/release gate.'}
    summary['goalRate'] = summary['goals'] / args.runs
    summary['installedPackMods'] = outcomes[0].get('installedPackMods', [])
    if args.scenario == 'g1-dribble':
        summary['controlledDribbleAdvanceMetres'] = [o.get('controlledDribbleAdvanceMetres') for o in outcomes]
    (output / 'summary.json').write_text(json.dumps(summary, indent=2) + '\n')
    print(json.dumps(summary, indent=2))
    print('Evidence:', output)
    return 1 if summary['errors'] else 0


if __name__ == '__main__':
    sys.exit(main())
