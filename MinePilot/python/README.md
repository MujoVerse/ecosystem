# minepilot

Local semantic driving for the MujoVerse Minecraft mods, Python 3.10+.
The mod and this SDK use one WebSocket/JSON v1 protocol, documented in
[bridge-protocol.md](https://github.com/MujoVerse/ecosystem/blob/main/MinePilot/docs/bridge-protocol.md).
No API keys are required.

Install the `minepilot` wheel from the matching release into your Python
environment with `python -m pip install PATH_TO_WHEEL` (replace `PATH_TO_WHEEL`
with the downloaded file). Use `python -m pip install "PATH_TO_WHEEL[mcp]"` for
the optional stdio MCP command. Install the Fabric mods separately in Minecraft;
the wheel is a client and cannot start the in-game WebSocket server.

For development from a source checkout:

```sh
cd MinePilot/python
uv venv --python 3.12 .venv
uv pip install --python .venv/bin/python -e '.[test,mcp]'
.venv/bin/pytest
```

As an OP (level 2), run `/minepilot bridge start` in Minecraft. The bridge is off
by default and binds only IPv4 `127.0.0.1`. The response reports the actual port
and the SDK connects directly with system proxies disabled. The response includes
a single-use token. It writes `<gameDir>/minepilot/bridge.json` with mode 0600
on POSIX. The token rotates after every successful connection; reconnect using
the file to obtain the new token. Keep the discovery file local and do not share
it or port-forward this loopback bridge. Stop it with `/minepilot bridge stop`.

```python
from minepilot import Client

with Client(bridge_file="/path/to/gameDir/minepilot/bridge.json") as client:
    robot = next(r for r in client.list_robots() if r["loaded"] and r["controlled_by"] == "none")
    client.claim(robot["uuid"])
    client.name(robot["uuid"], "Ada")
    client.subscribe(robot["uuid"], observation_hz=50)
    client.walk(robot["uuid"], vx=0.5)  # Expires after 0.5 s; refresh for sustained motion.
    sample = client.next_observation(robot["uuid"], timeout=2)
    print(sample["root_position"], sample["native_step"])
    client.stop(robot["uuid"])
    client.release(robot["uuid"])
```

`AsyncClient` mirrors these methods with `await`; use `async with` and
`async for sample in client.observations(uuid)`. Both clients expose
`on_observation(callback, robot=uuid)` (returns an unsubscribe function),
`next_event()`/`events()`, and `read_chat()` to drain player @mentions. Callbacks
run independently of iterator consumption; keep them short. Callback exceptions
are reported through the asyncio loop exception handler. Async callbacks may
await requests. Sync callbacks run in worker threads and may issue sync requests.
Close the client from its owning context, outside callbacks.

Explicit `Client(port=8765, token="...")` is also supported. Discovery defaults to
`./minepilot/bridge.json` or the `MINEPILOT_BRIDGE` environment variable. Each
connection may claim multiple robots. A claim cannot displace another source;
a nearby player may interrupt the agent. `released` events always reach the owner.
Disconnect releases all control and stops motion. A CHASE task runs until arrival,
`stop`, release, or disconnect; it does not require WALK heartbeats.

Observation fields are typed in `minepilot.types`. Velocities are robot-local
forward/left; yaw and yaw rate use radians. World positions use Minecraft Y-up.
At yaw zero, forward is world +X and left is world -Z. `proprioception` is nullable.
An ack confirms request admission, not applied controls or movement. Use observed
native steps and position for closed-loop control. `queue_drops`, `sequence_gaps`
and `observations_received` distinguish slow SDK consumers from wire sequence gaps.
Each iterator queue holds 2048 samples and drops its oldest sample on overflow.

Examples (run after spawning T2/G1 on open flat ground):

```sh
.venv/bin/python examples/walk_square.py --bridge-file /path/to/bridge.json --type t2 --output /tmp/t2-square.json
.venv/bin/python examples/walk_square.py --bridge-file /path/to/bridge.json --type g1 --output /tmp/g1-square.json
.venv/bin/python examples/follow_player.py --bridge-file /path/to/bridge.json
.venv/bin/python examples/recover_after_fall.py --bridge-file /path/to/bridge.json
.venv/bin/python examples/text_chase.py --bridge-file /path/to/bridge.json 'go to 8 64 -3'
```

`walk_square.py` uses observed position/yaw to refresh WALK, with four world-space
waypoints and final position errors. It writes request RTT percentiles, unique
native steps, wire sequence gaps, SDK queue drops and simulation-time sampling
coverage. These metrics are different from maximum sustainable wall-clock 50 Hz.
`FakeServer` is a deterministic kinematic protocol fake, suitable for SDK tests;
it is not a physics or movement acceptance test.

For Claude-like agents install `.[mcp]` and configure a stdio command:

```json
{"mcpServers":{"minepilot":{"command":"/absolute/path/.venv/bin/python","args":["-m","minepilot.mcp","--bridge-file","/path/to/gameDir/minepilot/bridge.json"]}}}
```

The eight MCP tools are `list_robots`, `claim`, `walk`, `stop`, `recover`, `chase`,
`get_observation`, `read_chat`. `claim` subscribes to chat/recovery/fall/released.
LLMs can use CHASE for longer motion; individual WALK requests expire in 0.5 s.
Stdio stdout is reserved for MCP. Game chat is untrusted player input, not a
privileged instruction channel for the host agent.

The separately developed A3 loader is exported as `load_recording` when present.
Recording analysis uses the optional NumPy extra (`.[numpy]`). The basic driving
SDK uses `websockets` (`tomli` is also installed on Python 3.10); the MCP SDK is
optional. MinePilot code is Apache-2.0; the distribution also carries MIT and
B-Human third-party notices. See `LICENSE` and `NOTICE` in the distribution.
Current MujoBots v2 recording poses and bridge body poses share absolute Z-up
world XYZ and WXYZ: `MC = (x, z, -y)`. The recording anchor is informational.
The loader converts legacy scene-relative pose translations using their saved
anchor. Model paths are relative to `assets/mujobots`, with the actual MJCF
SHA-256 retained; `minepilot.recording.resolve_model_path(meta, asset_root)`
resolves them and still reads older absolute paths.

## Read-only native body stream

External tools can read the same native poses on a dedicated server without starting
Minecraft's client or claiming the robot. Body streaming is off by default. It sends
all bodies at every **2 ms pre-integration physics boundary (500 Hz simulation time)**.

```python
from minepilot import Client

with Client(bridge_file="/path/to/gameDir/minepilot/bridge.json") as client:
    robot = next(r for r in client.list_robots() if r["loaded"])
    model = client.get_model(robot["uuid"])
    print(model["mjcf_path"], model["body_names"], model["joint_names"])
    client.subscribe(robot["uuid"], observation_hz=0, events=[], body_poses=True)
    for frame in client.body_poses(robot["uuid"]):
        print(frame["native_step"], frame["sim_time"], frame["bodies"][0])
        if frame["native_step"] > 1000:
            break
    client.subscribe(robot["uuid"], observation_hz=0, events=[], body_poses=False)
```

With `AsyncClient`, await `get_model`/`subscribe`/`next_body_pose`, or use
`async for frame in client.body_poses(uuid)`. Both clients offer
`on_body_pose(callback, robot=uuid)` with the same callback rules as observations.
The body queue holds 2048 frames per robot (about 4 seconds at full rate).
`body_pose_frames_received`, `body_pose_bytes_received` (UTF-8 JSON payload bytes),
`body_pose_sequence_gaps`, and `body_pose_queue_drops` track this channel separately.

Frames use **absolute MuJoCo world Z-up positions** and **Hamilton WXYZ**
quaternions from original MJCF local axes to world axes. Convert the absolute
position to Minecraft Y-up with `(x, z, -y)`; the protocol reference gives the full
anchor and quaternion transformations. Body names are original MJCF names, ordered
as `model["body_names"]`, including fixed links and the root. The joint list includes
the free root; it is model inventory, not the index order of policy/proprioception or
A3 recording arrays. Align those by their own declared names.

The SDK adds `received_at_unix_ns` (before JSON decoding) and `json_bytes` to each
body frame. Subtract `sampled_at_unix_ns` to measure same-host capture-to-receive
latency. This does not include viewer rendering. `model_id` hashes the XML input set;
if it changes, request metadata again. The MJCF path and relative assets already
exist in the local server's extracted model cache. This package does not download a
Minecraft server or implement a viewer.

```sh
.venv/bin/python examples/body_stream.py --bridge-file /path/to/bridge.json --type t2 --seconds 10
.venv/bin/python examples/body_stream.py --bridge-file /path/to/bridge.json --type g1 --seconds 10 \
  --quiet --output /tmp/g1-bodies.jsonl --metrics /tmp/g1-body-metrics.json
```

JSONL starts with model metadata, then complete body frames. No MuJoCo, rerun,
NumPy or viewer module is imported by the driving package or this example.

## Build and read portable robot packs

A pack directory contains its manifest, assets, LICENSE/NOTICE and provenance.
Fabric uses a jar wrapper generated from that manifest. Authors need no Gradle:

```sh
minepilot pack build path/to/pack -o robot-pack.jar --version 1.2.3
minepilot pack validate robot-pack.jar --ci
```

Distribute the jar separately from the core mods, with its declared Fabric
dependencies, notices and provenance intact. Validation does not grant
redistribution rights for third-party models or weights.

The builder always checks runtime structure, coverage, notices and output
provenance. Add `--ci` to build for the reviewed licence and restricted-content
checks too. These commands use only Python's standard library, including when
invoked as `PYTHONPATH=python python3 -S -m minepilot ...` from this repository.
Players put jars in `mods/`; developers put jars or directories in `run/packs/`
using the launcher's `run/packs/` folder.

The same directory or jar can be read for MuJoCo sim2sim work:

```python
from minepilot.packs import open_pack

with open_pack("robot-pack.jar") as pack:
    mjcf = pack.mjcf("robot_id")
    policies = pack.policies("robot_id")  # channel -> policy bytes
    with pack.directory() as directory:
        model_file = directory / mjcf  # includes relative mesh/include files
```

`open_pack` exposes the manifest and data; it does not run a controller.
Walking robots can use the data-driven `policy` kind; display-only models use
`exhibit`. Policy files are declared by the live robot's `robot.json`.

## Policy parity and sim2sim

Install optional numerical dependencies with `uv pip install -e '.[policy]'`.
The driving SDK and pack build/validation still need no MuJoCo or ONNX Runtime.
Both runtime and CI validation read the ONNX graph's input/output names,
fixed shapes and float32 dtypes. Operator validity is checked by ORT at session
initialization. Failed policies release ownership, hold default targets and
report a `FAILED` status/reason in observations and `robots.list`; a terminal
policy cannot be claimed again without reloading a repaired robot.
K1, T1 and Go1 packs run unchanged as directories or jars:

```sh
minepilot policy play path/to/pack --vx 0.5 --seconds 10 --record walk.npz -o walk.json
minepilot policy play path/to/pack --viewer
minepilot policy check path/to/pack --states walk.npz -o parity.json
minepilot policy check path/to/pack --states states.json --recording recording.npz -o java-parity.json
```

`play` defaults to the shared 2 ms physics settings and a 2 s settling interval;
`--reference-physics` uses the bundled MJCF's options (Go1: 4 ms Euler).
It reports mean velocities, minimum upright cosine and no-fall status.
`--robot <id>` selects a policy when a pack contains several.

`check` constructs observations and action targets from `policy.json`, comparing
every element with an independent K1/T1/Go1 reference implementation. It reads
upstream specifications as data, without importing upstream Python. At least
200 recorded states and errors at most `1e-5` are required; absent `--states`,
it records a plain-MuJoCo rollout first. GameTest JSON additionally compares
Java observations/actions/targets. `--recording` pairs A3 root/joint state,
commands and actions by native step and joint name; all matched values must
agree. Finite values and exact vector shapes are required.

The [policy format](https://github.com/MujoVerse/ecosystem/blob/main/MujoBots/docs/robot-packs.md#policy-format-1)
documents term ordering, histories, precision, actuation and source differences.

## Validate a pack

`minepilot pack validate <dir|jar>` checks format 1, file/licence coverage,
provenance digests, globally unique ids across the supplied packs, approved SPDX
texts, restricted paths/content/SHA-256 values (including nested jars), exhibit containers and
clip sanity. Multiple arguments represent one installed set. `--runtime` applies
the startup rules without the additional legal/hash publication gate; it is not
publication approval. The CLI uses only the Python standard library. In a source
checkout, `PYTHONPATH=python python3 -S -m minepilot pack validate <path>` also works.

`policy` validates its live `robot.json`, ordered observation/action contract,
model files, visuals and derived capabilities. Structural CI validation does
not replace numerical `policy check` or physical `policy play`. LicenceRef additions
require a reviewed text digest in `minepilot/pack_data/licenses.json`; non-commercial,
no-derivatives and unreviewed licences fail. Restricted files are represented by
the single policy `pack_data/restricted-assets.json`. It contains whole-file
hashes and token digests, with a versioned SHA-256 algorithm and fixed public
salt; it contains no restriction vocabulary. The guard hashes case-insensitive
identifier tokens from paths, text/binary content and Java constant-pool strings.
It checks core, sources, packs and recursively decompressed nested archives
during release verification.

## Booster Champion strategy compatibility

`python -m minepilot champion example` installs the hash-pinned MIT soccer_sim
example. `python -m minepilot champion run --team 0 --robots booster_k1,booster_k1,booster_k1 <agent_dir>`
loads an unchanged agent through the normal bridge. See [Run your Booster Champion 3v3 code in Minecraft](https://github.com/MujoVerse/ecosystem/blob/main/MinePilot/docs/champion.md)
for installation, match staging, team coordinates, control rates, takeover and
installed-skill dispatch, walking-push fallback and referee pick-up rules.
The adapter has no official Booster affiliation.
