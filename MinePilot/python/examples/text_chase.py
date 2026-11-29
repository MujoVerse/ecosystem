"""Rule-based text -> CHASE, for example 'go to 8 64 -3' / '走到 8 64 -3'."""
import argparse
import math
import re
from minepilot import Client


def parse_target(text):
    match=re.search(r'(?:go\s+to|走到)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)',text,re.I)
    if not match:raise ValueError('Use: go to X Y Z / 走到 X Y Z')
    return [float(value) for value in match.groups()]


def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--bridge-file');p.add_argument('command');a=p.parse_args()
    target=parse_target(a.command)
    with Client(bridge_file=a.bridge_file) as client:
        robot=next(r for r in client.list_robots() if r['loaded'] and r['controlled_by']=='none');rid=robot['uuid']
        client.claim(rid);client.subscribe(rid,20)
        try:
            client.chase(rid,target)
            # Keep the connection alive for the task; closing releases the driver immediately.
            for state in client.observations(rid):
                if math.hypot(target[0]-state['root_position'][0],target[2]-state['root_position'][2])<.25:
                    print('Target reached',state['root_position']);break
        except KeyboardInterrupt:pass
        finally:
            try:client.stop(rid);client.release(rid)
            except Exception:pass


if __name__=='__main__':main()
