import asyncio
import math
import threading

import pytest
from minepilot import Client, AsyncClient, BridgeError
from minepilot.testing import FakeServer, T2, G1


@pytest.mark.parametrize('robot', [T2, G1])
def test_sync_read_only_full_body_stream(tmp_path, robot):
    with FakeServer(bridge_file=tmp_path/'bridge.json') as fake:
        with Client(bridge_file=fake.bridge_file) as client:
            model = client.get_model(robot)
            assert model['quaternion_order'] == 'wxyz'
            assert model['joint_names'][0] == 'floating_base_joint'
            assert model['body_names'][0] == model['root_body']
            accepted = client.subscribe(robot, 0, [], body_poses=True)
            assert accepted['body_pose_hz'] == 500
            iterator = client.body_poses(robot)
            frames = [next(iterator) for _ in range(30)]
            assert all(b['native_step'] == a['native_step'] + 1 for a, b in zip(frames, frames[1:]))
            assert frames[-1]['sim_time'] - frames[0]['sim_time'] == pytest.approx(.058)
            for frame in frames:
                assert frame['model_id'] == model['model_id']
                assert [b['name'] for b in frame['bodies']] == model['body_names']
                assert all(sum(v*v for v in b['quaternion']) == pytest.approx(1) for b in frame['bodies'])
                assert frame['bodies'][0]['position'] == [0, 0, 1]
                assert frame['json_bytes'] > 0
                assert frame['received_at_unix_ns'] >= frame['sampled_at_unix_ns']
            assert client.body_pose_sequence_gaps == client.body_pose_queue_drops == 0
            assert client.body_pose_bytes_received > 0
            assert next(r for r in client.list_robots() if r['uuid'] == robot)['controlled_by'] == 'none'
            iterator.close()


async def test_async_stream_coexists_with_observations_and_callback(tmp_path):
    with FakeServer(bridge_file=tmp_path/'bridge.json') as fake:
        async with AsyncClient(bridge_file=fake.bridge_file) as client:
            callback_seen = asyncio.Event()
            async def callback(frame):
                assert frame['phase'] == 'before_physics_step'
                callback_seen.set()
            unsubscribe = client.on_body_pose(callback, T2)
            await client.subscribe(T2, 50, body_poses=True)
            iterator = client.body_poses(T2)
            frames = [await anext(iterator) for _ in range(25)]
            await asyncio.wait_for(callback_seen.wait(), 2)
            assert (await client.next_observation(T2, 2))['robot'] == T2
            assert frames[1]['native_step'] - frames[0]['native_step'] == 1
            assert client.body_pose_frames_received >= 25
            unsubscribe()
            await iterator.aclose()
            await client.subscribe(T2, 0, [], body_poses=False)
            while True:
                try:
                    await client.next_body_pose(T2, .03)
                except TimeoutError:
                    break
            with pytest.raises(BridgeError):
                await client.request('subscribe', robot=T2, body_poses='yes')


def test_body_stream_is_opt_in_and_sync_callback(tmp_path):
    with FakeServer(bridge_file=tmp_path/'bridge.json') as fake:
        with Client(bridge_file=fake.bridge_file) as client:
            client.subscribe(T2)
            with pytest.raises(TimeoutError):
                client.next_body_pose(T2, .05)
            seen = threading.Event()
            cancel = client.on_body_pose(lambda frame: seen.set(), T2)
            client.subscribe(T2, 0, [], body_poses=True)
            assert seen.wait(2)
            cancel()


async def test_resubscribe_preserves_gap_accounting_for_inflight_frames(tmp_path):
    with FakeServer(bridge_file=tmp_path/'bridge.json') as fake:
        async with AsyncClient(bridge_file=fake.bridge_file) as client:
            await client.subscribe(T2, 50, body_poses=True)
            await asyncio.sleep(.08)
            for _ in range(8):
                await client.subscribe(T2, 50, body_poses=True)
                await asyncio.sleep(.015)
            assert client.sequence_gaps == client.body_pose_sequence_gaps == 0


@pytest.mark.parametrize('steps,times,expected', [([1, 2, 3], [0, .002, .004], True), ([1, 1, 2], [0, .002, .004], False), ([1, 2, 3], [0, .003, .006], False)])
def test_measurement_rejects_duplicates_and_wrong_time_cadence(steps, times, expected):
    import importlib.util
    from pathlib import Path
    spec = importlib.util.spec_from_file_location('body_stream_example', Path(__file__).parents[1]/'examples/body_stream.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    class ScriptedClient:
        body_pose_frames_received = 0
        body_pose_sequence_gaps = 0
        body_pose_queue_drops = 0
        def __init__(self): self.index = 0
        def get_model(self, robot): return dict(model_id='model', body_names=['root'], joint_names=['base'])
        def subscribe(self, *args, **kwargs): pass
        def next_body_pose(self, *args, **kwargs):
            i = self.index; self.index += 1; self.body_pose_frames_received += 1
            return dict(model_id='model', frame='mujoco_world_z_up', quaternion_order='wxyz', native_step=steps[i], sim_time=times[i],
                sampled_at_unix_ns=1000000000+i*2000000, received_at_unix_ns=1000000000+i*2000000, json_bytes=100,
                bodies=[dict(name='root', position=[0, 0, 1], quaternion=[1, 0, 0, 0])])
    result = module.record_bodies(ScriptedClient(), dict(uuid='robot', type='t2'), seconds=.004, quiet=True)
    assert result['passed'] is expected
