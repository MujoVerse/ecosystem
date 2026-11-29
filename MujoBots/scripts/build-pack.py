#!/usr/bin/env python3
"""Hydrate declared inputs, then invoke the standard-library pack builder."""
import argparse
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT.parent / 'MinePilot/python'))
from minepilot.packs import record_provenance, relative

p = argparse.ArgumentParser(description=__doc__)
p.add_argument('--pack', required=True, type=Path)
p.add_argument('--out', type=Path, help='Output jar')
p.add_argument('--version')
p.add_argument('--library', action='append', default=[], help='Declared nested path=prepared jar')
p.add_argument('--record-provenance', action='store_true')
p.add_argument('--with-local-booster', action='store_true',
               help='Include pinned local Booster candidate data in this same pack; never for publication')
p.add_argument('--booster-recovery', type=Path,
               help='Reviewed K1/T1 recovery export root; requires --with-local-booster')
p.add_argument('--gait', choices=['official', 'bhuman', 'combined'], help='K1/T1 gait alternative or shared-model profiles')
p.add_argument('--official-gaits', type=Path, help='Source-pinned official export root')
p.add_argument('--official-football', type=Path, help='Pinned local K1/T1 football export root; requires shared motion profiles')
a = p.parse_args()
if a.booster_recovery and not a.with_local_booster:
    p.error('--booster-recovery requires --with-local-booster')
if a.gait and (not a.with_local_booster or not a.booster_recovery):
    p.error('--gait requires --with-local-booster and --booster-recovery')
if a.gait in ('official', 'combined') and not a.official_gaits:
    p.error('--gait official/combined requires --official-gaits')
if a.official_gaits and a.gait not in ('official', 'combined'):
    p.error('--official-gaits requires --gait official/combined')
if a.official_football and a.gait != 'combined':
    p.error('--official-football requires --gait combined')
if a.with_local_booster and not a.out:
    p.error('--with-local-booster requires --out')
directory = a.pack if a.pack.is_dir() else ROOT / 'packs' / a.pack
config_file = directory / 'pack-build.json'
config = json.loads(config_file.read_text()) if config_file.exists() else {}
for mapping in config.get('assets', []):
    source = directory / mapping['source']
    target = directory / relative(mapping['target'])
    if not source.is_dir():
        raise FileNotFoundError(f'Missing declared asset source: {source}')
    overrides = set(mapping.get('overrides', []))
    aliases = mapping.get('ids', {})
    expected = set()
    for file in sorted(source.rglob('*')):
        if file.is_file() and file.name != '.DS_Store':
            name = file.relative_to(source).as_posix()
            parts = name.split('/')
            parts[0] = aliases.get(parts[0], parts[0])
            name = '/'.join(parts)
            contents = file.read_bytes()
            if (aliases or mapping.get('metadata')) and (name == 'index.json' or name.endswith('/robot.json')):
                metadata = json.loads(contents)
                changed = False
                for robot in metadata.get('robots', [metadata]):
                    if robot.get('id') in aliases:
                        robot['id'] = aliases[robot['id']]
                        robot.update(mapping.get('names', {}).get(robot['id'], {}))
                        changed = True
                    patch = mapping.get('metadata', {}).get(robot.get('id'), {})
                    if patch:
                        robot.update(patch)
                        changed = True
                if changed:
                    contents = (json.dumps(metadata, indent=1, ensure_ascii=False) + '\n').encode()
            expected.add(name)
            dest = target / name
            # Authored notices are explicitly listed in the pack declaration.
            if name not in overrides and (not dest.exists() or dest.read_bytes() != contents):
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(contents)
    for dest in sorted(target.rglob('*')):
        if dest.is_file() and dest.relative_to(target).as_posix() not in expected | overrides:
            dest.unlink()
from speed_defaults import apply_pack as apply_speed_defaults
apply_speed_defaults(directory)
for library in a.library:
    name, source = library.split('=', 1)
    assert name in {v['file'] for v in config.get('libraries', [])}, 'Undeclared library'
    dest = directory / relative(name)
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, dest)
if a.record_provenance:
    record_provenance(directory)
if a.out:
    import os
    env = dict(os.environ, PYTHONPATH=str(ROOT.parent / 'MinePilot/python'))
    def build(pack_directory, version):
        command = [sys.executable, '-m', 'minepilot', 'pack', 'build', str(pack_directory), '-o', str(a.out)]
        if version:
            command += ['--version', version]
        subprocess.run(command, env=env, check=True)
    if a.with_local_booster:
        from booster_supplements import stage
        local = config.get('local_booster')
        if not isinstance(local, dict) or local.get('robot') not in ('K1', 'T1', 'T2'):
            p.error('This pack does not declare a supported local_booster robot')
        with tempfile.TemporaryDirectory(prefix='mujobots-local-booster-') as temporary:
            staged = Path(temporary) / directory.name
            result = stage(directory, staged, ROOT.parent / 'robot-sources/booster-images-20261116',
                           robot=local['robot'], recovery=a.booster_recovery)
            version = a.version or result['base_version']
            version += ('.' if '+' in version else '+') + 'booster.20261116.local'
            if a.booster_recovery:
                version += '.recovery.20261117'
            if a.gait:
                from gait_variants import apply
                result.update(apply(staged, variant=a.gait, official_export=a.official_gaits))
                if a.gait == 'official':
                    result['baseline_models_unchanged'] = False
                    result['serial_plant_changes'] = 'home keyframe only; unchanged dynamics and geometry'
                version += '.gait.' + a.gait
            if a.official_football:
                from official_football import stage as stage_football
                result.update(stage_football(staged, a.official_football))
                version += '.football.' + local['robot'].lower() + '.v' + str(result['football_format'])
            build(staged, version)
            print(json.dumps(dict(result, version=version, output=str(a.out.resolve())), sort_keys=True))
    else:
        build(directory, a.version)
elif not a.record_provenance:
    p.error('--out or --record-provenance is required')
