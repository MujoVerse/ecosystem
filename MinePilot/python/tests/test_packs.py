"""Small complete fixtures test each format-1 rule, including disguised deny hashes."""
import hashlib
import json
from pathlib import Path
import struct
from zipfile import ZipFile, ZIP_DEFLATED

import pytest
from minepilot import packs


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value))


def seal(root):
    path = root / 'provenance.json'
    write_json(path, {'format': 1, 'sources': [{'url': 'https://example.org/robot', 'revision': '0123456789', 'transformations': ['Test fixture triangle and one pose.']}],
                      'files': {p.relative_to(root).as_posix(): hashlib.sha256(p.read_bytes()).hexdigest() for p in root.rglob('*') if p.is_file() and p != path}})


@pytest.fixture
def pack(tmp_path):
    root = tmp_path / 'pack'
    assets = root / packs.ASSETS
    robot = assets / 'exhibits/demo_bot'
    robot.mkdir(parents=True)
    (root / 'LICENSE').write_text('MIT test fixture licence')
    (robot / 'LICENSE').write_text('MIT test fixture licence')
    data = struct.pack('<4sIII', b'RVM1', 1, 3, 3)
    data += struct.pack('<24f', *([0, 0, 0, 0, 1, 0, 0, 0] * 3)) + struct.pack('<3I', 0, 1, 2)
    (robot / 'mesh.rvmesh').write_bytes(data)
    (robot / 'pose.rmr').write_bytes(struct.pack('<4sIIIf10f', b'RMR1', 1, 1, 1, 30, *([0] * 6 + [1, 0, 0, 0])))
    write_json(robot / 'robot.json', {'format': 'mujobots-exhibit', 'version': 1, 'id': 'demo_bot', 'bodies': ['root'], 'name': 'Demo', 'nameZh': 'Demo', 'maker': 'Fixture', 'year': None, 'category': 'other', 'dof': 0, 'heightMetres': 1, 'licenseSpdx': 'MIT', 'source': 'https://example.org', 'blurb': '', 'blurbZh': '',
               'meshes': [{'body': 'root', 'resource': 'mesh.rvmesh', 'color': [1,1,1,1], 'metallic': 0, 'smoothness': 0}], 'clips': {'pose': {'resource': 'pose.rmr', 'label': 'Pose', 'loop': True}}, 'defaultClip': 'pose'})
    write_json(root / 'fabric.mod.json', {'schemaVersion': 1, 'id': 'demo_pack', 'depends': {'mujobots': '>=0.5.0'}, 'custom': {'mujobots:pack': packs.ASSETS + 'packs/demo.json'}})
    write_json(assets / 'packs/demo.json', {'format': 1, 'id': 'demo', 'version': '1.0.0', 'name': {'en': 'Demo'}, 'robots': [],
        'exhibits': [{'id': 'demo_bot', 'kind': 'exhibit', 'root': 'exhibits/demo_bot/'}],
        'files': [{'glob': '**', 'spdx': 'MIT', 'holder': 'Fixture author', 'notice': 'exhibits/demo_bot/LICENSE'}], 'provenance': 'provenance.json'})
    seal(root)
    return root


def manifest(root, mutate):
    path = root / packs.ASSETS / 'packs/demo.json'
    value = json.loads(path.read_text())
    mutate(value)
    write_json(path, value)
    seal(root)


def test_valid_directory_and_jar_and_install_set(pack, tmp_path):
    result = packs.validate(pack)
    assert result['exhibits'] == 1
    jar = tmp_path / 'demo.jar'
    with ZipFile(jar, 'w') as archive:
        for path in pack.rglob('*'):
            if path.is_file():
                archive.write(path, path.relative_to(pack).as_posix())
    assert packs.validate(jar) == result
    ids, installed = set(), set()
    packs.validate(pack, installed_ids=ids, installed_packs=installed)
    assert ids == {'demo_bot'} and installed == {'demo'}
    with pytest.raises(packs.PackError, match='uniqueness'):
        packs.validate(jar, installed_ids=ids, installed_packs=installed)


@pytest.mark.parametrize('mutation,rule', [
    (lambda m: m.update(format=2), 'schema'),
    (lambda m: m.update(format=True), 'schema'),
    (lambda m: m.update(id='../oops'), 'schema'),
    (lambda m: m.update(name={}), 'schema'),
    (lambda m: m.update(robots={}), 'schema'),
    (lambda m: m['files'][0].update(glob='exhibits/**'), 'coverage'),
    (lambda m: m['files'].append(dict(m['files'][0])), 'coverage'),
    (lambda m: m['files'][0].update(notice='missing'), 'licence'),
    (lambda m: m['files'][0].update(notice='../LICENSE'), 'schema'),
    (lambda m: m['exhibits'].append(dict(m['exhibits'][0])), 'uniqueness'),
    (lambda m: m['exhibits'][0].update(kind='unknown'), 'schema'),
    (lambda m: m['exhibits'][0].update(root='exhibits/../'), 'schema'),
    (lambda m: m['exhibits'][0].update(root='exhibits/missing/'), 'schema'),
    (lambda m: m.update(provenance='missing.json'), 'coverage'),
])
def test_structure_rules(pack, mutation, rule):
    manifest(pack, mutation)
    for ci in (True, False):
        with pytest.raises(packs.PackError, match=rule):
            packs.validate(pack, ci=ci)


@pytest.mark.parametrize('spdx', ['CC-BY-NC-4.0', 'CC-BY-ND-4.0', 'All rights reserved', 'LicenseRef-Unreviewed', 'GPL-3.0-only'])
def test_spdx_publication_allowlist(pack, spdx):
    manifest(pack, lambda m: m['files'][0].update(spdx=spdx))
    assert packs.validate(pack, ci=False)
    with pytest.raises(packs.PackError, match='unapproved SPDX'):
        packs.validate(pack)


def test_reviewed_license_ref_pins_actual_text(pack, monkeypatch, tmp_path):
    db = tmp_path / 'db'
    db.mkdir()
    write_json(db / 'licenses.json', {'spdx': [], 'reviewedLicenseRefs': {'LicenseRef-Reviewed': '0' * 64}})
    monkeypatch.setattr(packs, 'DATA', db)
    manifest(pack, lambda m: m['files'][0].update(spdx='LicenseRef-Reviewed'))
    with pytest.raises(packs.PackError, match='unreviewed licence text'):
        packs.validate(pack)


@pytest.mark.parametrize('file', ['LICENSE', 'assets/mujobots/exhibits/demo_bot/LICENSE'])
def test_missing_licence(pack, file):
    (pack / file).unlink()
    with pytest.raises(packs.PackError, match='licence'):
        packs.validate(pack, ci=False)


def test_provenance_digest_and_coverage(pack):
    (pack / 'LICENSE').write_text('Tampered')
    with pytest.raises(packs.PackError, match='SHA-256 mismatch'):
        packs.validate(pack)
    seal(pack)
    value = json.loads((pack / 'provenance.json').read_text())
    value['files'].pop('LICENSE')
    write_json(pack / 'provenance.json', value)
    with pytest.raises(packs.PackError, match='every shipped file'):
        packs.validate(pack)


def test_policy_uses_live_robot_json_schema(pack):
    def policy(m):
        m['exhibits'] = []
        m['robots'] = [{'id': 'b1', 'kind': 'policy', 'root': 'robots/b1/'}]
    manifest(pack, policy)
    with pytest.raises(packs.PackError, match='empty robot root'):
        packs.validate(pack)
    root = pack / packs.ASSETS / 'robots/b1'
    root.mkdir(parents=True)
    write_json(root / 'robot.json', {})
    seal(pack)
    for ci in (True, False):
        with pytest.raises(packs.PackError, match='schema'):
            packs.validate(pack, ci=ci)


@pytest.mark.parametrize('target,offset,value', [
    ('mesh.rvmesh', 0, b'NOPE'), ('mesh.rvmesh', 4, struct.pack('<I', 2)),
    ('mesh.rvmesh', 16, struct.pack('<f', float('nan'))),
    ('mesh.rvmesh', 112, struct.pack('<I', 3)),
    ('pose.rmr', 0, b'NOPE'), ('pose.rmr', 8, struct.pack('<I', 2)),
    ('pose.rmr', 12, struct.pack('<I', 0)), ('pose.rmr', 16, struct.pack('<f', 0)),
    ('pose.rmr', 20, struct.pack('<f', float('inf'))), ('pose.rmr', 44, struct.pack('<f', 0)),
])
def test_exhibit_container_sanity(pack, target, offset, value):
    path = pack / packs.ASSETS / 'exhibits/demo_bot' / target
    data = bytearray(path.read_bytes())
    data[offset:offset + len(value)] = value
    path.write_bytes(data)
    seal(pack)
    with pytest.raises(packs.PackError, match='exhibit'):
        packs.validate(pack)


def test_triangle_budget(pack):
    mesh = pack / packs.ASSETS / 'exhibits/demo_bot/mesh.rvmesh'
    data = mesh.read_bytes()
    mesh.write_bytes(data[:12] + struct.pack('<I', 150003) + data[16:112] + data[112:] * 50001)
    seal(pack)
    with pytest.raises(packs.PackError, match='triangle budget'):
        packs.validate(pack)


def test_hash_deny_even_renamed_and_nested(pack, monkeypatch, tmp_path):
    db = tmp_path / 'db'
    db.mkdir()
    (db / 'licenses.json').write_bytes((packs.DATA / 'licenses.json').read_bytes())
    payload = b'restricted regression fixture'
    write_json(db / 'restricted-assets.json', {'sha256': [hashlib.sha256(payload).hexdigest()]})
    monkeypatch.setattr(packs, 'DATA', db)
    path = pack / packs.ASSETS / 'exhibits/demo_bot/ordinary.dat'
    path.write_bytes(payload)
    seal(pack)
    with pytest.raises(packs.PackError, match='restricted file'):
        packs.validate(pack)
    path.unlink()
    with ZipFile(pack / 'runtime.jar', 'w') as archive:
        archive.writestr('another-name.dat', payload)
    seal(pack)
    with pytest.raises(packs.PackError, match='restricted file'):
        packs.validate(pack)


@pytest.fixture
def token_guard(tmp_path, monkeypatch):
    policy = json.loads((packs.DATA / 'restricted-assets.json').read_text())
    marker, document = 'ReleaseGuardFixture', 'release-guard-fixture.md'
    policy['tokenSha256'] = [packs.restriction_token_digest(value, policy)
                            for value in (marker, document, 'G' * 65)]
    db = tmp_path / 'token-policy'
    write_json(db / 'restricted-assets.json', policy)
    monkeypatch.setattr(packs, 'DATA', db)
    return marker, document


def class_fixture(value):
    pool = b''
    for index, text in enumerate((b'Fixture', b'java/lang/Object', value)):
        pool += b'\x01' + struct.pack('>H', len(text)) + text
        if index < 2:
            pool += b'\x07' + struct.pack('>H', 1 if index == 0 else 3)
    return struct.pack('>IHHH', 0xCAFEBABE, 0, 65, 6) + pool + struct.pack('>7H', 0x21, 2, 4, 0, 0, 0, 0)


@pytest.mark.parametrize('kind', ['class-path', 'source-path', 'doc-path', 'renamed-content', 'nested-content'])
def test_release_content_guard_rejects_planted_entries(tmp_path, kind, token_guard):
    marker, document = token_guard
    names = {'class-path': f'dev/fixture/{marker}.class',
             'source-path': f'dev/fixture/{marker}.java',
             'doc-path': f'docs/{document}'}
    jar = tmp_path / 'planted.jar'
    if kind == 'nested-content':
        nested = tmp_path / 'nested.zip'
        with ZipFile(nested, 'w', compression=ZIP_DEFLATED) as archive:
            archive.writestr('renamed.class', class_fixture(marker.encode()))
        assert marker.lower().encode() not in nested.read_bytes().lower()
    with ZipFile(jar, 'w') as archive:
        if kind == 'nested-content':
            archive.writestr('libs/library.jar', nested.read_bytes())
        elif kind == 'renamed-content':
            archive.writestr('ordinary.class', class_fixture(marker.swapcase().encode()))
        elif kind == 'class-path':
            archive.writestr(names[kind], class_fixture(b'ordinary'))
        else:
            archive.writestr(names[kind], b'planted entry')
    files = packs.Files(jar)
    try:
        with pytest.raises(packs.PackError, match='restricted-content') as rejection:
            packs.verify_restricted_files(files)
        if kind == 'nested-content':
            assert '!/renamed.class' in str(rejection.value)
    finally:
        files.close()


@pytest.mark.parametrize('name,payload', [
    ('dev.example.ReleaseGuardFixture.java', b'ordinary'),
    ('dev/example/ReleaseGuardFixture$Nested.class', class_fixture(b'ordinary')),
    ('ordinary.java', b'dev.example.ReleaseGuardFixture.method()'),
    ('ordinary.md', b'\xff ReleaseGuardFixture\n'),
    ('ordinary.dat', b'\xff ReleaseGuardFixture\n'),
    ('ordinary.class', class_fixture(b'G' * 65)),
    ('renamed.dat', class_fixture(b'G' * 65)),
    ('ordinary.class', class_fixture(b'[LReleaseGuardFixture;')),
])
def test_token_guard_handles_names_encodings_and_class_strings(tmp_path, token_guard, name, payload):
    jar = tmp_path / 'tokens.jar'
    with ZipFile(jar, 'w') as archive:
        archive.writestr(name, payload)
    files = packs.Files(jar)
    try:
        with pytest.raises(packs.PackError, match='restricted token at'):
            packs.verify_restricted_files(files)
    finally:
        files.close()


@pytest.mark.parametrize('restricted', [False, True])
def test_native_magic_uses_raw_token_scanning(tmp_path, token_guard, restricted):
    marker, _ = token_guard
    data = struct.pack('>II', 0xCAFEBABE, 2) + b'\0' * 40
    data += marker.encode() if restricted else b'ordinary'
    jar = tmp_path / 'native.jar'
    with ZipFile(jar, 'w') as archive:
        archive.writestr('natives/library.dylib', data)
    files = packs.Files(jar)
    try:
        if restricted:
            with pytest.raises(packs.PackError, match='restricted token at'):
                packs.verify_restricted_files(files)
        else:
            packs.verify_restricted_files(files)
    finally:
        files.close()


def test_class_extension_still_rejects_malformed_bytecode(tmp_path, token_guard):
    jar = tmp_path / 'malformed.jar'
    with ZipFile(jar, 'w') as archive:
        archive.writestr('ordinary.class', struct.pack('>IHHH', 0xCAFEBABE, 0, 2, 2) + b'\0')
    files = packs.Files(jar)
    try:
        with pytest.raises(packs.PackError, match='unknown class constant-pool tag'):
            packs.verify_restricted_files(files)
    finally:
        files.close()


def test_class_constant_pool_wide_slots_and_truncation():
    text = lambda value: b'\x01' + struct.pack('>H', len(value)) + value
    pool = text(b'ordinary') + b'\x05' + b'\0' * 8 + b'\x06' + b'\0' * 8 + text(b'final')
    data = struct.pack('>IHHH', 0xCAFEBABE, 0, 65, 7) + pool
    assert list(packs.class_constant_strings(data)) == [b'ordinary', b'final']
    with pytest.raises(packs.PackError, match='truncated class string'):
        list(packs.class_constant_strings(data[:-2]))


def test_release_content_guard_allows_generic_spi(tmp_path):
    jar = tmp_path / 'allowed.jar'
    with ZipFile(jar, 'w') as archive:
        archive.writestr('dev/mujobots/api/BallSkill.java',
                         b'interface BallSkill {} // shooting is provided by installed mods')
    files = packs.Files(jar)
    try:
        packs.verify_restricted_files(files)
    finally:
        files.close()


def test_cli_reports_rejection(pack, capsys):
    assert packs.main(['pack', 'validate', str(pack)]) == 0
    manifest(pack, lambda m: m.update(format=99))
    assert packs.main(['pack', 'validate', str(pack)]) == 1
    assert 'INVALID: schema' in capsys.readouterr().err


def test_glob_contract():
    assert packs.glob_match('robots/t2/model/a.xml', 'robots/t2/**')
    assert not packs.glob_match('robots/t2/model/a.xml', 'robots/t2/*')
    assert packs.glob_match('mesh/a.rvm', 'mesh/?.rvm')

@pytest.mark.parametrize('mutation', [
    lambda r: r.pop('year'), lambda r: r['clips']['pose'].pop('label'),
    lambda r: r['meshes'][0].pop('color'), lambda r: r.update(heightMetres=float('nan')),
])
def test_exhibit_catalogue_shape(pack, mutation):
    path = pack / packs.ASSETS / 'exhibits/demo_bot/robot.json'
    value = json.loads(path.read_text())
    mutation(value)
    write_json(path, value)
    seal(pack)
    with pytest.raises(packs.PackError, match='exhibit'):
        packs.validate(pack, ci=False)


def test_symlink_escape(pack, tmp_path):
    outside = tmp_path / 'outside'
    outside.write_text('not part of the pack')
    (pack / 'outside').symlink_to(outside)
    with pytest.raises(packs.PackError, match='symlink escapes'):
        packs.validate(pack)

@pytest.mark.parametrize('id', ['t2', 'g1'])
def test_incomplete_builtin_cannot_enable_saved_entity(pack, id):
    robot = pack / packs.ASSETS / f'robots/{id}'
    robot.mkdir(parents=True)
    (robot / 'LICENSE').write_text('MIT')
    def change(m):
        m['robots'] = [{'id': id, 'kind': 'builtin:' + id, 'root': f'robots/{id}/'}]
        m['exhibits'] = []
    manifest(pack, change)
    with pytest.raises(packs.PackError, match='robot.json'):
        packs.validate(pack, ci=False)
    write_json(robot / 'robot.json', {})
    seal(pack)
    with pytest.raises(packs.PackError, match='schema'):
        packs.validate(pack, ci=False)


def test_reject_numeric_string_height(pack):
    path = pack / packs.ASSETS / 'exhibits/demo_bot/robot.json'
    value = json.loads(path.read_text())
    value['heightMetres'] = '1.0'
    write_json(path, value)
    seal(pack)
    with pytest.raises(packs.PackError, match='exhibit'):
        packs.validate(pack, ci=False)


def test_installed_asset_conflict_is_atomic(pack, tmp_path):
    import shutil
    other = tmp_path / 'other'
    shutil.copytree(pack, other)
    path = other / packs.ASSETS / 'packs/demo.json'
    data = json.loads(path.read_text())
    data['id'] = 'other'
    data['exhibits'] = []
    write_json(path, data)
    seal(other)
    ids, installed, assets = set(), set(), {}
    packs.validate(pack, ci=False, installed_ids=ids, installed_packs=installed, installed_assets=assets)
    with pytest.raises(packs.PackError, match='conflicting asset path'):
        packs.validate(other, ci=False, installed_ids=ids, installed_packs=installed, installed_assets=assets)
    assert installed == {'demo'} and ids == {'demo_bot'}


def test_build_portable_directory_and_open_outside_game(pack, tmp_path):
    (pack / 'fabric.mod.json').unlink()
    root = pack / packs.ASSETS / 'exhibits/demo_bot'
    (root / 'model.xml').write_text('<mujoco><worldbody/></mujoco>')
    (root / 'controller.onnx').write_bytes(b'example policy bytes')
    manifest(pack, lambda m: m['exhibits'][0].update(
        mjcf='model.xml', policies={'controller': 'controller.onnx'}))
    assert packs.validate(pack)['exhibits'] == 1
    jar = tmp_path / 'portable.jar'
    assert packs.main(['pack', 'build', str(pack), '-o', str(jar), '--version', '2.3.4', '--ci']) == 0
    assert packs.validate(jar)['mode'] == 'ci'
    for source in (pack, jar):
        with packs.open_pack(source) as opened:
            name = opened.mjcf('demo_bot')
            assert opened.policies('demo_bot') == {'controller': b'example policy bytes'}
            with opened.directory() as directory:
                assert (directory / name).read_text() == '<mujoco><worldbody/></mujoco>'
    with ZipFile(jar) as archive:
        mod = json.loads(archive.read('fabric.mod.json'))
        assert mod['version'] == '2.3.4'
        assert mod['custom']['mujobots:pack'] == packs.ASSETS + 'packs/demo.json'
    first = jar.read_bytes()
    packs.build_pack(pack, jar, version='2.3.4', ci=True)
    assert jar.read_bytes() == first
    assert json.loads((pack / packs.ASSETS / 'packs/demo.json').read_text())['version'] == '1.0.0'


def test_build_failure_preserves_deliverable(pack, tmp_path):
    jar = tmp_path / 'pack.jar'
    packs.build_pack(pack, jar)
    original = jar.read_bytes()
    manifest(pack, lambda m: m.update(format=99))
    with pytest.raises(packs.PackError, match='schema'):
        packs.build_pack(pack, jar)
    assert jar.read_bytes() == original


def test_local_build_and_ci_review_use_same_validation_rules(pack, tmp_path):
    manifest(pack, lambda m: m['files'][0].update(spdx='LicenseRef-Local-Review'))
    jar = tmp_path / 'pack.jar'
    assert packs.build_pack(pack, jar)['mode'] == 'runtime'
    with pytest.raises(packs.PackError, match='unapproved SPDX'):
        packs.validate(jar, ci=True)


@pytest.mark.parametrize('name', ['C:/outside.xml', 'C:outside.xml', '../outside.xml', '/outside.xml'])
def test_portable_paths_reject_cross_platform_escape(name):
    with pytest.raises(packs.PackError, match='unsafe path'):
        packs.relative(name)


@pytest.mark.parametrize('mod_id', ['invalid mod id', 'Uppercase', 'x' * 65])
def test_build_rejects_invalid_generated_fabric_identity(pack, tmp_path, mod_id):
    (pack / 'fabric.mod.json').unlink()
    manifest(pack, lambda m: m.update(fabric={'id': mod_id}))
    with pytest.raises(packs.PackError, match='invalid Fabric mod id'):
        packs.build_pack(pack, tmp_path / 'bad.jar')


def test_pack_directory_excludes_repository_metadata(pack, tmp_path):
    (pack / '.git').mkdir()
    (pack / '.git/config').write_text('Repository configuration, not pack data')
    (pack / '.DS_Store').write_bytes(b'Finder metadata')
    jar = tmp_path / 'pack.jar'
    packs.build_pack(pack, jar, ci=True)
    with ZipFile(jar) as archive:
        assert '.git/config' not in archive.namelist()
        assert '.DS_Store' not in archive.namelist()


@pytest.mark.parametrize("visual", [None, "absent"])
def test_live_robot_requires_visual_data(pack, visual):
    root = pack / packs.ASSETS / "robots/fixture"
    root.mkdir(parents=True)
    (root / "model.xml").write_text("<mujoco/>")
    robot = {"format": "mujobots-robot", "version": 1, "id": "fixture", "kind": "fixture:kind",
             "name": {"en": "Fixture"}, "category": "robot", "parameters": {},
             "mjcf": "model.xml", "width": 1, "height": 1,
             "capabilities": {"walk": [-1, 1, 1, 1], "head": [0, 0, 0, 0],
                              "shotSpeed": [1, 1], "recovery": False, "dribble": False}}
    if visual is None:
        robot["visual"] = None
    write_json(root / "robot.json", robot)
    manifest(pack, lambda m: m.update(robots=[{"id": "fixture", "kind": "fixture:kind", "root": "robots/fixture/"}]))
    with pytest.raises(packs.PackError, match="live robot fixture requires visual data"):
        packs.validate(pack, ci=False)


@pytest.mark.parametrize("materials", ["Original MJCF RGBA", None, [], 42, False, {}, {"metal": {"color": [1, 1, 1, 1], "metallic": .1, "smoothness": .3}}, "absent"])
def test_live_visual_material_table_type(pack, tmp_path, materials):
    root = pack / packs.ASSETS / "robots/fixture"
    root.mkdir(parents=True)
    (root / "model.xml").write_text("<mujoco/>")
    write_json(root / "robot.json", {
        "format": "mujobots-robot", "version": 1, "id": "fixture", "kind": "fixture:kind",
        "name": {"en": "Fixture"}, "category": "robot", "parameters": {},
        "mjcf": "model.xml", "width": 1, "height": 1,
        "capabilities": {"walk": [-1, 1, 1, 1], "head": [0, 0, 0, 0],
                         "shotSpeed": [1, 1], "recovery": False, "dribble": False},
        "visual": {"file": "visuals.json"}, "joints": {"profile": "profile.json", "names": "joints"}})
    write_json(root / "profile.json", {"joints": []})
    write_json(root / "visuals.json", {} if materials == "absent" else {"materials": materials})
    manifest(pack, lambda m: m.update(robots=[{"id": "fixture", "kind": "fixture:kind", "root": "robots/fixture/"}]))
    jar = tmp_path / "fixture.jar"
    with ZipFile(jar, "w") as archive:
        for path in pack.rglob("*"):
            if path.is_file():
                archive.write(path, path.relative_to(pack).as_posix())
    for path in (pack, jar):
        for ci in (False, True):
            if materials == "absent" or isinstance(materials, dict):
                assert packs.validate(path, ci=ci)
            else:
                with pytest.raises(packs.PackError, match="visual materials must be an object"):
                    packs.validate(path, ci=ci)
