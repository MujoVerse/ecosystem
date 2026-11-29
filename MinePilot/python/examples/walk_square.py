"""Closed-loop WALK square and reproducible loopback telemetry measurements."""
from __future__ import annotations
import argparse
import json
import math
import statistics
import time
from pathlib import Path
from minepilot import Client


def percentile(values, p):
    ordered = sorted(values)
    return ordered[min(len(ordered)-1, int((len(ordered)-1)*p))] if ordered else 0


def walk_square(client: Client, robot: dict, *, side: float = 1.5, timeout: float = 160, tolerance: float = .22) -> dict:
    """Four waypoints; steers from physical root position/yaw rather than elapsed motion time."""
    robot_id = robot['uuid']
    client.claim(robot_id)
    received_before, gaps_before, drops_before = client.observations_received, client.sequence_gaps, client.queue_drops
    client.subscribe(robot_id, 50)
    initial = client.get_observation(robot_id)
    start = initial['root_position']
    waypoints = [[start[0]+side, start[1], start[2]], [start[0]+side, start[1], start[2]-side],
                 [start[0], start[1], start[2]-side], [start[0], start[1], start[2]]]
    latencies = []
    samples = []
    reached = []
    deadline = time.monotonic() + timeout
    wall_start = time.monotonic()
    minimum_upright = 1.
    try:
        for target in waypoints:
            while True:
                if time.monotonic() >= deadline:
                    raise TimeoutError(f'Square timed out at waypoint {len(reached)+1}: target={target}, last={sample}')
                # Poll one physical snapshot for control; drain streaming samples for the measurement.
                sample = client.get_observation(robot_id)
                minimum_upright = min(minimum_upright, sample['upright'])
                dx, dz = target[0]-sample['root_position'][0], target[2]-sample['root_position'][2]
                distance = math.hypot(dx, dz)
                if distance < tolerance:
                    client.stop(robot_id)
                    reached.append(dict(target=target, observed=sample['root_position'], error_m=distance))
                    break
                angle = math.atan2(-dz, dx) - sample['yaw']
                angle = math.atan2(math.sin(angle), math.cos(angle))
                # Low-speed forward WALK works even for a G1 pack without lateral/backward references.
                vx = min(.55, max(.16, distance*.75)) * max(0, math.cos(angle))
                yaw = max(-robot['capabilities']['maximumYawRate'], min(robot['capabilities']['maximumYawRate'], angle*1.5))
                before = time.perf_counter_ns()
                client.walk(robot_id, vx, 0, yaw)
                latencies.append((time.perf_counter_ns()-before)/1e6)
                # A normal 20 Hz server coalesces native-step samples into batches; do not confuse
                # several immediately received frames with duplicate observations.
                until = time.monotonic() + .08
                while time.monotonic() < until:
                    try:
                        samples.append(client.next_observation(robot_id, timeout=max(.001, until-time.monotonic())))
                    except TimeoutError:
                        break
        client.stop(robot_id)
        final = client.get_observation(robot_id)
        steps = [s['native_step'] for s in samples]
        times = [s['native_time'] for s in samples]
        expected_intervals = (times[-1]-times[0])*50 if len(times)>1 else 0
        native_missing = sum(max(0, round((b-a)*50)-1) for a,b in zip(times,times[1:]))
        return dict(robot=robot_id, type=robot['type'], side_m=side, waypoints=reached,
            passed=len(reached)==4, wall_seconds=time.monotonic()-wall_start,
            return_error_m=math.hypot(final['root_position'][0]-start[0], final['root_position'][2]-start[2]),
            minimum_upright=minimum_upright,
            latency_ms=dict(count=len(latencies), median=statistics.median(latencies) if latencies else 0,
                            p95=percentile(latencies,.95), p99=percentile(latencies,.99), maximum=max(latencies,default=0)),
            observations=dict(requested_hz=50, consumed=len(samples), received=client.observations_received-received_before,
                unique_native_steps=len(set(steps)), sequence_gaps=client.sequence_gaps-gaps_before,
                sdk_queue_drops=client.queue_drops-drops_before, native_missing_intervals=native_missing,
                sampling_drop_rate=native_missing/max(1,expected_intervals),
                native_duration=times[-1]-times[0] if times else 0,
                observed_simulation_hz=(len(samples)-1)/(times[-1]-times[0]) if len(times)>1 else 0,
                wall_receive_hz=(client.observations_received-received_before)/(time.monotonic()-wall_start)))
    finally:
        # Do not issue stop after a player has already interrupted the agent.
        try:
            client.stop(robot_id)
            client.release(robot_id)
        except Exception:
            pass


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bridge-file')
    parser.add_argument('--type', choices=['t2','g1'], default='t2')
    parser.add_argument('--robot')
    parser.add_argument('--side',type=float,default=1.5)
    parser.add_argument('--timeout',type=float,default=160)
    parser.add_argument('--output',type=Path)
    args=parser.parse_args()
    with Client(bridge_file=args.bridge_file) as client:
        robot=next(r for r in client.list_robots() if r['loaded'] and (r['uuid']==args.robot if args.robot else r['type'] == args.type and r['controlled_by']=='none'))
        try:
            result=walk_square(client,robot,side=args.side,timeout=args.timeout)
        except Exception as exc:
            result=dict(passed=False,robot=robot['uuid'],type=robot['type'],error=str(exc))
        rendered=json.dumps(result,indent=2)
        print(rendered,flush=True)
        if args.output:
            args.output.parent.mkdir(parents=True,exist_ok=True)
            args.output.write_text(rendered+'\n')
        if not result['passed']:
            raise SystemExit(1)


if __name__=='__main__':
    main()
