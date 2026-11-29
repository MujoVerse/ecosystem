"""Build a T2 pack for local use from an existing matching, lawfully held export."""
import argparse,hashlib,json,shutil,tempfile
from pathlib import Path
from minepilot.packs import record_provenance, build_pack
p=argparse.ArgumentParser(description=__doc__);p.add_argument('inputs',type=Path,help='Directory containing model/, profile.json and the three RVMLP files');p.add_argument('--out',type=Path,required=True);a=p.parse_args();base=Path(__file__).resolve().parent;expected=json.loads((base/'local-inputs.json').read_text());
with tempfile.TemporaryDirectory() as t:
 pack=Path(t)/'pack';shutil.copytree(base/'pack',pack);target=pack/'assets/mujobots/robots/t2'
 for name,digest in expected.items():
  source=a.inputs/name
  if not source.is_file() or hashlib.sha256(source.read_bytes()).hexdigest()!=digest: p.exit(2,'Missing or incompatible local input: '+name+'\n')
  dest=target/name;dest.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(source,dest)
 record_provenance(pack);print(build_pack(pack,a.out,version='0.5.1-rc.1+local'))
