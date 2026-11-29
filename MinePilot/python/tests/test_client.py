import asyncio
import json
import time
from pathlib import Path

import pytest
from minepilot import AsyncClient, BridgeError, Client
from minepilot.testing import FakeServer, T2, G1
from websockets.asyncio.client import connect
from websockets.exceptions import ConnectionClosed


@pytest.fixture
def fake(tmp_path):
    with FakeServer(bridge_file=tmp_path / 'bridge.json') as server:
        yield server


def test_sync_full_session_callback_and_observation(fake):
    with Client(bridge_file=fake.bridge_file) as client:
        assert len(client.list_robots()) == 2
        assert client.list_players()[0]['name'] == 'Steve'
        assert client.claim(T2)['controlled_by'] == 'agent'
        assert client.name(T2, 'Ada')['name'] == 'Ada'
        seen = []
        unsubscribe = client.on_observation(lambda o: seen.append(o), robot=T2)
        client.subscribe(T2, 50)
        assert client.walk(T2, 100, -100, 100)['vx'] == 3
        client.head(T2, .2, .1)
        first = client.next_observation(T2, 2)
        client.walk(T2, .5)
        time.sleep(.1)
        last = client.get_observation(T2)
        assert last['root_position'][0] > first['root_position'][0]
        assert last['native_step'] > first['native_step']
        assert last['head_yaw'] == .2
        assert seen
        unsubscribe()
        client.stop(T2)
        client.release(T2)
        assert client.next_event(2)['data']['reason'] == 'Agent released'
        assert client.sequence_gaps == 0


async def test_async_commands_and_iterators(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        await client.claim(T2)
        await client.subscribe(T2, 50)
        await client.chase(T2, [1, 0, 0])
        samples = []
        async for observation in client.observations(T2):
            samples.append(observation)
            if len(samples) == 4:
                break
        assert samples[-1]['root_position'][0] > samples[0]['root_position'][0]
        assert len({o['native_step'] for o in samples}) == 4
        await client.stop(T2)
        await client.release(T2)
        events = client.events()
        assert (await anext(events))['event'] == 'released'
        await events.aclose()


@pytest.mark.parametrize('first', [dict(v=1, id=1, type='hello', token='wrong'), dict(v=1, id=1, type='robots.list'), dict(v=2, id=1, type='hello', token='wrong')])
async def test_bad_auth_and_first_message_close(fake, first):
    async with connect(f'ws://127.0.0.1:{fake.port}') as socket:
        await socket.send(json.dumps(first))
        assert not json.loads(await socket.recv())['ok']
        with pytest.raises(ConnectionClosed):
            await socket.recv()


async def test_token_is_single_use_and_discovery_rotates(fake):
    token = fake.token
    async with AsyncClient(port=fake.port, token=token):
        assert fake.token != token
        assert json.loads(Path(fake.bridge_file).read_text())['token'] == fake.token
        with pytest.raises(BridgeError, match='auth'):
            async with AsyncClient(port=fake.port, token=token):
                pass
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        assert len(await client.list_robots()) == 2


async def test_player_interrupt_and_disconnect_release(fake):
    client = await AsyncClient(bridge_file=fake.bridge_file).connect()
    await client.claim(T2)
    fake.player_interrupt(T2)
    event = await client.next_event(2)
    assert event['data']['reason'] == 'Player takeover'
    with pytest.raises(BridgeError, match='controlled'):
        await client.claim(T2)
    with pytest.raises(BridgeError, match='not_owner'):
        await client.walk(T2, 1)
    fake.player_release(T2)
    await client.claim(T2)
    fake.disconnect_clients()
    await asyncio.sleep(.05)
    await client.close()
    async with AsyncClient(bridge_file=fake.bridge_file) as other:
        assert (await other.claim(T2))['controlled_by'] == 'agent'


async def test_second_agent_cannot_steal(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as one:
        await one.claim(T2)
        async with AsyncClient(bridge_file=fake.bridge_file) as two:
            with pytest.raises(BridgeError, match='controlled'):
                await two.claim(T2)
            with pytest.raises(BridgeError, match='not_owner'):
                await two.release(T2)


async def test_heartbeat_expires(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        await client.claim(T2)
        await client.walk(T2, 1)
        await asyncio.sleep(.65)
        observation = await client.get_observation(T2)
        assert observation['local_vx'] == 0
        assert .1 < observation['root_position'][0] < .6


async def test_recovery_head_and_capabilities(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        await client.claim(G1)
        assert (await client.walk(G1, -1, 1, 5)) == dict(vx=0, vy=0, yaw=1, expires_ms=500)
        with pytest.raises(BridgeError, match='unsupported'):
            await client.head(G1, 1, 1)
        with pytest.raises(BridgeError, match='recovery_unavailable'):
            await client.recover(G1)
        await client.claim(T2)
        await client.subscribe(T2)
        fake.fall(T2)
        assert (await client.next_event(2))['event'] == 'fall'
        assert (await client.recover(T2))['accepted']
        assert (await client.next_event(2))['event'] == 'recovery'


async def test_chat_drains_and_subscription_errors(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        await client.subscribe(T2, 0)
        fake.chat(T2, '@Ada follow Steve')
        assert (await client.next_event(2))['event'] == 'chat'
        assert (await client.read_chat(T2))[0]['data']['message'] == '@Ada follow Steve'
        assert await client.read_chat(T2) == []
        with pytest.raises(BridgeError):
            await client.subscribe(T2, 51)
        with pytest.raises(BridgeError):
            await client.request('joints', robot=T2)
        with pytest.raises(TimeoutError):
            await client.next_observation(T2, .05)


async def test_disconnect_unblocks_iterator(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        pending = asyncio.create_task(client.next_observation(T2))
        await asyncio.sleep(.02)
        fake.disconnect_clients()
        with pytest.raises(Exception):
            await asyncio.wait_for(pending, 2)


async def test_async_callback_can_request(fake):
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        received = asyncio.Event()
        async def callback(observation):
            assert (await client.get_observation(T2))['robot'] == T2
            received.set()
        unsubscribe = client.on_observation(callback, T2)
        await client.subscribe(T2, 10)
        await asyncio.wait_for(received.wait(), 2)
        unsubscribe()


def test_sync_reconnect_rebinds_event_and_reads_rotated_token(fake):
    client = Client(bridge_file=fake.bridge_file)
    for _ in range(2):
        client.connect()
        with pytest.raises(TimeoutError):
            client.next_event(.01)
        client.close()


async def test_concurrent_connect_and_reconnect(fake):
    client = AsyncClient(bridge_file=fake.bridge_file)
    try:
        await asyncio.gather(*(client.connect() for _ in range(5)))
        assert len(await client.list_robots()) == 2
        fake.disconnect_clients()
        await asyncio.sleep(.05)
        await client.connect()
        assert len(await client.list_robots()) == 2
    finally:
        await client.close()


def test_import_without_numpy_does_not_load_recording():
    import subprocess
    import sys
    source = '''
import sys
class NoNumpy:
    def find_spec(self, fullname, *args):
        if fullname == "numpy" or fullname.startswith("numpy."):
            raise ModuleNotFoundError("numpy intentionally unavailable", name="numpy")
sys.meta_path.insert(0, NoNumpy())
from minepilot import Client, AsyncClient
assert "numpy" not in sys.modules
'''
    subprocess.run([sys.executable, '-c', source], check=True)


async def test_local_client_never_uses_system_proxy(fake, monkeypatch):
    import websockets.asyncio.client
    # If the SDK allowed system proxy resolution, this would try a dead proxy instead of loopback.
    monkeypatch.setattr(websockets.asyncio.client, 'get_proxy', lambda uri: 'http://127.0.0.1:1')
    async with AsyncClient(bridge_file=fake.bridge_file) as client:
        assert len(await client.list_robots()) == 2
