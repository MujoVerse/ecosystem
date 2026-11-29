"""Follow the nearest player on loaded, flat ground; Ctrl-C stops and releases."""
import argparse
import math
import time
from minepilot import Client

p=argparse.ArgumentParser(description=__doc__);p.add_argument('--bridge-file');a=p.parse_args()
with Client(bridge_file=a.bridge_file) as client:
    robot=next(r for r in client.list_robots() if r['loaded'] and r['controlled_by']=='none');rid=robot['uuid']
    client.claim(rid)
    try:
        while True:
            state=client.get_observation(rid);position=state['root_position']
            players=[p for p in client.list_players() if p['dimension']==robot['dimension']]
            if players:
                player=min(players,key=lambda p: math.dist(p['position'],position))
                target=player['position']
                if math.hypot(target[0]-position[0],target[2]-position[2])>1.5:
                    client.chase(rid,target)
                else:client.stop(rid)
            else:client.stop(rid)
            time.sleep(.25)
    except KeyboardInterrupt:
        pass
    finally:
        try:client.stop(rid);client.release(rid)
        except Exception:pass
