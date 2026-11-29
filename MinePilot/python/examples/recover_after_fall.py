"""Wait for a measured T2 fall, then request robot-owned GET_UP recovery."""
import argparse
from minepilot import Client

p=argparse.ArgumentParser(description=__doc__);p.add_argument('--bridge-file');a=p.parse_args()
with Client(bridge_file=a.bridge_file) as client:
    robot=next(r for r in client.list_robots() if r['loaded'] and r['type'] == 't2' and r['controlled_by']=='none');rid=robot['uuid']
    client.claim(rid);client.subscribe(rid,20)
    try:
        for state in client.observations(rid):
            if state['recovery']['available']:
                client.recover(rid)
                print('GET_UP requested; recovery owns body:',client.get_observation(rid)['recovery'])
                break
    except KeyboardInterrupt:pass
    finally:
        try:client.release(rid)
        except Exception:pass
