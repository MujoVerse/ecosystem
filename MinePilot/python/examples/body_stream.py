"""Print or record every native body at 500 Hz, without a Minecraft client or a claim.

Also measures same-host capture-to-receive latency and JSON/WebSocket bandwidth.
No viewer, MuJoCo, Rerun or NumPy dependency is needed.
"""
from __future__ import annotations
import argparse
import json
import math
import statistics
import time
from pathlib import Path
from minepilot import Client


def percentile(values, fraction):
    values = sorted(values)
    return values[min(len(values)-1, math.ceil((len(values)-1)*fraction))]


def record_bodies(client, robot, *, seconds=10., output=None, quiet=False):
    rid = robot['uuid']
    model = client.get_model(rid)
    received_before = client.body_pose_frames_received
    sequence_before = client.body_pose_sequence_gaps
    drops_before = client.body_pose_queue_drops
    client.subscribe(rid, 0, [], body_poses=True)
    sink = Path(output).open('w') if output else None
    if sink:
        sink.write(json.dumps(dict(type='robot.model', data=model), separators=(',', ':'))+'\n')
    latencies, steps, sim_times, arrivals, sizes = [], [], [], [], []
    final_frame = None
    deadline = time.monotonic() + max(30, seconds*5)
    try:
        while True:
            if time.monotonic() > deadline:
                raise TimeoutError('Body stream did not complete the requested simulation interval')
            frame = client.next_body_pose(rid, timeout=5)
            assert frame['frame'] == 'mujoco_world_z_up' and frame['quaternion_order'] == 'wxyz'
            assert frame['model_id'] == model['model_id']
            assert [b['name'] for b in frame['bodies']] == model['body_names']
            assert all(abs(sum(v*v for v in b['quaternion'])-1) < 1e-5 for b in frame['bodies'])
            latencies.append((frame['received_at_unix_ns']-frame['sampled_at_unix_ns'])/1e6)
            steps.append(frame['native_step']); sim_times.append(frame['sim_time'])
            arrivals.append(frame['received_at_unix_ns']); sizes.append(frame['json_bytes'])
            if sink:
                sink.write(json.dumps(dict(type='body_pose', data=frame), separators=(',', ':'))+'\n')
            if not quiet:
                root = frame['bodies'][0]
                print(f"step={frame['native_step']} t={frame['sim_time']:.3f} bodies={len(frame['bodies'])} {root['name']}={root['position']}", flush=True)
            final_frame = frame
            if sim_times[-1] - sim_times[0] >= seconds:
                break
    finally:
        if sink:
            sink.close()
        client.subscribe(rid, 0, [], body_poses=False)
    wall = (arrivals[-1]-arrivals[0])/1e9
    simulated = sim_times[-1]-sim_times[0]
    missing = sum(max(0, b-a-1) for a,b in zip(steps,steps[1:]))
    nonconsecutive = sum(b != a+1 for a,b in zip(steps,steps[1:]))
    bad_time_intervals = sum(abs(b-a-.002) > 1e-8 for a,b in zip(sim_times,sim_times[1:]))
    sequence_gaps = client.body_pose_sequence_gaps-sequence_before
    queue_drops = client.body_pose_queue_drops-drops_before
    # Account for messages AFTER the first boundary, avoiding a one-frame endpoint bias.
    json_bytes = sum(sizes[1:])
    ws_bytes = sum(size + (2 if size < 126 else 4 if size < 65536 else 10) for size in sizes[1:])
    result = dict(robot=rid, type=robot['type'], model=model,
        passed=nonconsecutive==0 and bad_time_intervals==0 and len(set(steps))==len(steps) and sequence_gaps==queue_drops==0,
        claimed=False, physics_hz=500, phase='before_physics_step', body_count=len(model['body_names']),
        joint_count=len(model['joint_names']), consumed_frames=len(steps), unique_steps=len(set(steps)), first_step=steps[0], last_step=steps[-1],
        sim_seconds=simulated, wall_receive_seconds=wall, native_rate_hz=(len(steps)-1)/simulated,
        wall_rate_hz=(len(steps)-1)/wall, received_frames=client.body_pose_frames_received-received_before,
        sequence_gaps=sequence_gaps, sdk_queue_drops=queue_drops, nonconsecutive_steps=nonconsecutive,
        invalid_sim_time_intervals=bad_time_intervals,
        missing_native_steps=missing, json_payload_bytes=json_bytes, json_mean_frame_bytes=statistics.mean(sizes),
        json_bytes_per_wall_second=json_bytes/wall, websocket_bytes_per_wall_second=ws_bytes/wall,
        json_bytes_per_sim_second=json_bytes/simulated,
        capture_to_receive_ms=dict(count=len(latencies), median=statistics.median(latencies), p95=percentile(latencies,.95),
            p99=percentile(latencies,.99), minimum=min(latencies), maximum=max(latencies)),
        final_sample=final_frame,
        latency_clock='server Instant.now and Python time.time_ns, same-host UTC; received timestamp before JSON decoding',
        bandwidth_scope='measured UTF-8 JSON payload; WebSocket adds known unmasked frame header; TCP/IP excluded')
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bridge-file')
    parser.add_argument('--type', choices=['t2', 'g1'], default='t2')
    parser.add_argument('--robot')
    parser.add_argument('--seconds', type=float, default=10.)
    parser.add_argument('--output', type=Path, help='JSONL: model header then all body frames')
    parser.add_argument('--metrics', type=Path)
    parser.add_argument('--quiet', action='store_true')
    args = parser.parse_args()
    with Client(bridge_file=args.bridge_file) as client:
        robot = next(r for r in client.list_robots() if r['loaded'] and (r['uuid']==args.robot if args.robot else r['type'] == args.type))
        result = record_bodies(client, robot, seconds=args.seconds, output=args.output, quiet=args.quiet)
        # Read-only viewers must not take authority as a side-effect of observing.
        result['controlled_by_after'] = next(r['controlled_by'] for r in client.list_robots() if r['uuid']==robot['uuid'])
    rendered = json.dumps(result, indent=2)
    if args.metrics:
        args.metrics.parent.mkdir(parents=True, exist_ok=True)
        args.metrics.write_text(rendered+'\n')
    print(rendered)
    if not result['passed']:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
