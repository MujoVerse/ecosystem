#!/usr/bin/env python3
"""Check release archives and nested libraries using the shared pack validator."""
import argparse
import io
import json
from pathlib import Path
import struct
import sys
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'MinePilot/python'))
from minepilot.packs import DATA, Files, PackError, restriction_token_digest, validate, verify_restricted_files


def class_fixture(value):
    pool = b""
    for index, text in enumerate((b"Fixture", b"java/lang/Object", value)):
        pool += b"\x01" + struct.pack(">H", len(text)) + text
        if index < 2:
            pool += b"\x07" + struct.pack(">H", 1 if index == 0 else 3)
    return struct.pack(">IHHH", 0xCAFEBABE, 0, 65, 6) + pool + struct.pack(">7H", 0x21, 2, 4, 0, 0, 0, 0)


def self_test():
    policy = json.loads((DATA / 'restricted-assets.json').read_text())
    marker, document = 'ReleaseGuardFixture', 'release-guard-fixture.md'
    policy['tokenSha256'] = [restriction_token_digest(value, policy) for value in (marker, document)]
    cases = {
        'class-path': (f'dev/fixture/{marker}$Nested.class', class_fixture(b'ordinary')),
        'source-path': (f'dev/fixture/{marker}.java', b'planted'),
        'doc-path': (f'docs/{document}', b'planted'),
        'renamed-content': ('renamed.class', class_fixture(marker.encode())),
    }
    with tempfile.TemporaryDirectory(prefix='mujobots-release-guard-') as temp:
        nested = io.BytesIO()
        with ZipFile(nested, 'w', compression=ZIP_DEFLATED) as archive:
            archive.writestr('ordinary.txt', marker.swapcase())
        assert marker.lower().encode() not in nested.getvalue().lower(), 'Nested fixture must require decompression'
        cases['nested-content'] = ('libs/library.jar', nested.getvalue())
        for label, (name, content) in cases.items():
            path = Path(temp) / f'{label}.jar'
            with ZipFile(path, 'w') as archive:
                archive.writestr(name, content)
            files = Files(path)
            try:
                try:
                    verify_restricted_files(files, policy=policy)
                except PackError as error:
                    if 'restricted token at' not in str(error):
                        raise AssertionError(f'{label}: wrong rejection: {error}') from error
                    if label == 'nested-content' and '!/ordinary.txt' not in str(error):
                        raise AssertionError(f'{label}: guard did not inspect the inner entry: {error}') from error
                else:
                    raise AssertionError(f'{label}: guard did not reject the planted entry')
            finally:
                files.close()
            print(f'PASS self-test {label}: synthetic planted archive rejected')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--ci', action='store_true')
    p.add_argument('--restricted-only', action='store_true', help='Scan any mod archive without pack-specific structural rules')
    p.add_argument('--self-test', action='store_true')
    p.add_argument('jars', nargs='*', type=Path)
    a = p.parse_args()
    if a.self_test:
        self_test()
    elif not a.jars:
        p.error('provide at least one archive or --self-test')
    ids, packs, assets = set(), set(), {}
    for path in a.jars:
        if a.ci or a.restricted_only:
            files = Files(path)
            try:
                verify_restricted_files(files)
            finally:
                files.close()
        if not a.restricted_only:
            with ZipFile(path) as archive:
                names = archive.namelist()
                mod = json.loads(archive.read('fabric.mod.json'))
                pointer = mod.get('custom', {}).get('mujobots:pack')
                if pointer:
                    print(validate(path, ci=a.ci, installed_ids=ids, installed_packs=packs, installed_assets=assets))
                    for nested in mod.get('jars', []):
                        with ZipFile(io.BytesIO(archive.read(nested['file']))) as library:
                            assert 'fabric.mod.json' in library.namelist(), 'Nested library needs Fabric metadata'
                else:
                    assert not any(n.startswith(('assets/mujobots/robots/', 'assets/mujobots/exhibits/',
                                                 'assets/mujobots/textures/robots/')) for n in names), 'Core contains robot assets'
                    assert not mod.get('jars'), 'Core contains nested libraries'
                    assert path.stat().st_size < 10_000_000, 'Core must be <10 MB'
        print(f'PASS {path.name}: {path.stat().st_size} bytes')


if __name__ == '__main__':
    main()
