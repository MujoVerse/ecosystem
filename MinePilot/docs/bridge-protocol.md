# MinePilot local bridge protocol v1

The shared-model motion/football extension adds `motion.profiles`,
`football.capabilities`, `football.models`, leased `football` requests and
`football.cancel`, without changing existing `shoot` messages. See the
[typed interface contract](../../MujoBots/docs/motion-football.zh-CN.md).
Only executable providers advertise actions. Candidate model catalogs never
grant a capability. The matching core declares `mujobots_football_api_v1`.
Request-option admission additionally requires `mujobots_football_options_v1`.
The local official K1 provider accepts close-range `SHOOT` and `PASS` with
`foot=0` only; unsupported foot selection returns `unsupported` before changing
the current command. `football.models` reports adapted sources for the entity's
selected motion profile, not for the robot's default profile.

The A2 bridge lives entirely in MinePilot. MujoBots remains the in-process robot API;
there is one WebSocket protocol and one Python package, `minepilot`. This document,
the protocol implementation and the SDK were written independently. MineBot source
and documentation were not accessed.

## Start, discovery and authentication

The bridge is **off by default**, including after a world/server restart. Only an
OP with permission level 2 or above may use these commands (including status):

```text
/minepilot bridge start [port]   # default 8765; 0 requests an ephemeral port
/minepilot bridge status
/minepilot bridge stop
```

The listener binds **127.0.0.1 only**, never a wildcard/IPv6/external address.
If the requested port is busy it binds a free ephemeral port and reports the actual
port. Start prints the port and a random 256-bit **single-use** token to the invoking
OP. It also writes `<gameDir>/minepilot/bridge.json`:

```json
{"v":1,"host":"127.0.0.1","port":8765,"token":"<unused-token>"}
```

On POSIX, the file is created with mode **0600 before writing the token** and then
atomically replaces the old discovery record. Unsupported POSIX permissions or
atomic replacement fall back to the OS's normal file access/move semantics.
Stop removes the file and releases connections/tickets. It is a local bearer secret;
there is no remote auth or TLS endpoint. Browser `Origin` handshakes are rejected.
The Python SDK explicitly disables system proxies (`websockets>=15`, `proxy=None`)
so even a configured HTTP/WebSocket proxy cannot route local credentials externally.
Text messages are limited to 64 KiB; binary WebSocket messages are rejected.

The first message must be `hello`. A bad/missing/reused token receives an error and
a WebSocket close (1008); an unauthenticated socket times out after five seconds.
Each successful hello consumes the token and rotates `bridge.json` to a new token.
An already authenticated connection remains valid until closed. Reconnects should
reread the file. A token copied from the start message works for only one connection.
No token is placed in a WebSocket URL, observation, status reply or agent label.

## Envelopes and errors

All JSON messages contain `"v":1`. Client requests contain a string or numeric `id`
and a string `type`. Replies echo that id; several requests may be outstanding.

```json
{"v":1,"id":12,"type":"walk","robot":"<full-uuid>","vx":0.5,"vy":0,"yaw":0}
{"v":1,"id":12,"ok":true,"result":{"vx":0.5,"vy":0,"yaw":0,"expires_ms":500}}
{"v":1,"id":13,"ok":false,"error":{"code":"not_owner","message":"Claim this robot first"}}
```

`id:null` is used if a malformed request did not provide a usable id. Errors include
`auth`, `version`, `invalid_request`, `unknown_type`, `robot_unavailable`,
`controlled`, `not_owner`, `unsupported`, `invalid_target`, `recovery_unavailable`,
`name_conflict`, `io`. An authenticated invalid request does not disconnect the
session. Unknown commands, including joint/torque/root-transform commands, fail.
A slow connection with over 256 queued outgoing frames or over 256 pending server
requests is closed; it cannot accumulate unbounded work on the game thread.

A success acknowledges **server-thread admission**. It does not mean a controller
has applied torques or that the robot has moved. Check observations and native steps.

## Requests

Fields below are in addition to `v`, `id`, `type`. All numbers must be finite.
`robot` always means a full UUID, independent of a user-assigned name.

| Type | Fields | Successful result / behavior |
| --- | --- | --- |
| `hello` | `token: string` | `{session, protocol:1, command_timeout_ms:500}`; first message only |
| `robots.list` | none | Array of robot discovery records, including saved unloaded entries |
| `players.list` | none | Array of `{uuid,name,position:[x,y,z],dimension}` for online players; supports the nearest-player example |
| `claim` | `robot` | Robot record; idempotent for the current owner; refuses any other active controller |
| `release` | `robot` | `{released:true}`; caller must own it; cancels WALK/CHASE/head and removes ticket immediately |
| `name` | `robot,name` | Updated robot record; caller must own it; 1–32 Unicode letters/digits, `_`, `-`; case-insensitive unique across the saved roster |
| `walk` | `robot,vx,vy,yaw` | Actual clamped `{vx,vy,yaw,expires_ms:500}`; body forward/lateral m/s and yaw rad/s; replaces CHASE |
| `shoot` | `robot,ball,heading,speed` | `{accepted:true,expires_ms:500}`; installed BallSkill only, world X/-Z heading in radians and speed in m/s clamped to capabilities; loaded same-world football within 48 blocks; replaces WALK/CHASE |
| `head` | `robot,yaw,pitch` | `{accepted:true}`; radians, clamped to capabilities; `unsupported` for a robot with no head joints |
| `recover` | `robot` | `{accepted:true}` only if the robot accepts its own recovery; cancels held WALK/CHASE; otherwise `recovery_unavailable` |
| `chase` | `robot,target:[x,y,z]` | `{accepted:true}`; reuses player CHASE ground validation and `DriveMath.chase`; loaded support within 48 blocks and within 0.3 m of the robot's current floor height |
| `subscribe` | `robot,observation_hz:0..50,events:[...],body_poses?:bool` | Echoes frequency/events and body flags; default Hz 20, events empty, body stream off; replaces previous subscription for that robot |
| `get_observation` | `robot` | One current observation; does not require a claim/subscription |
| `robot.model` | `robot` | MJCF path/asset identity, XML hashes, root body and ordered original body/joint names; read-only |

SDK `stop(robot)` and MCP `stop` send `walk` with three zeros. `observation_hz:0`
is an events-only subscription. Allowed event names are `recovery`, `fall`,
`released`, `chat`. The Python SDK defaults to all four.
`head`, `walk`, `shoot`, `recover`, `chase`, `name` require ownership. Observation and listing
are read-only and do not claim control. A saved but unloaded robot is listed with
`loaded:false` and its last known position/capabilities/name; operations on it fail
`robot_unavailable` until its chunk is loaded. Listing never silently spawns or
teleports a robot. Actual robot entity persistence is still Minecraft's responsibility.

SHOOT is refreshed within 500 ms, obeys the final referee/recovery gates and ends
on WALK/stop, release, disconnect or player takeover. It calls the existing
`RobotControlContext.shoot` path; the robot's installed BallSkill (a pack model or
`mujobots:ball_skill` provider) owns the action. Robots that do not advertise
shooting return `unsupported`. `match.snapshot` is a
read-only robot-facing MineArena view; supply `dimension` when several matches exist.
`ball_id` is the physical ball UUID used by SHOOT; `match_id` is the stable
match identity (currently equal to the ball UUID). A missing/unloaded ball omits
its `ball` position. Per-player `fallen_seconds` and `pickups` are cumulative
simulation-time referee metrics, saved with the match.

A robot record has this form (capability values differ between T2/G1 asset packages):

```json
{
  "uuid":"069c9add-703d-460a-9f91-88bff808b1d7",
  "name":"Ada","type":"t2",
  "position":[8.5,65.98,8.5],"dimension":"minecraft:overworld",
  "loaded":true,"controlled_by":"agent",
  "capabilities":{
    "minimumForward":-1.5,"maximumForward":3,"maximumLateral":1,"maximumYawRate":2,
    "minimumHeadYaw":-1.13446,"maximumHeadYaw":1.13446,
    "minimumHeadPitch":-0.349066,"maximumHeadPitch":0.436332,
    "shooting":false,"minimumShotSpeed":1,"maximumShotSpeed":9
  }
}
```

`controlled_by` is `none`, `agent`, `player`, or `other`. Claim uses
`ControllableRobot.claimControl` and never steals a player's or another source's
lease. Each connection owns a distinct `InterruptibleRobotControlSource` per claimed
robot. A nearby player entering via normal right-click or `/minepilot drive` wins:
the source releases, motion/task requests clear, and the agent receives a `released`
event with reason `Player takeover`. A connection may control several robots.

All Minecraft/physics reads, command admission, source callbacks, names and chunk
tickets run on the server thread; network threads only move text and schedule work.
`RobotCommandRules` still gates commands at MujoBots's native execution boundary.
Recovery retains body/torque priority. There is no joint-level control in v1.

WALK expires after 500 ms of wall-clock time unless refreshed. CHASE is an explicit
longer task: it continues while the connection owns the robot, until its 0.25 m
arrival radius, a new WALK/CHASE, stop, recovery, release or disconnect. It follows
a straight flat-ground path, without obstacle pathfinding. Disconnect immediately
releases all authority and zeros motion. Claim adds a moving chunk ticket at the
robot's chunk (radius 2 / level 31; the centre entity-ticks and immediate neighbours
block-tick, keeping collision terrain loaded). Disconnect
retains the last ticket for **five wall-clock minutes**, then removes it. Explicit
release, player takeover, robot removal and bridge stop remove it immediately.
A new claim reuses/refreshes a retained ticket. Tickets do not survive a server restart.

Names use MinePilot's persistent entity attachment `minepilot:robot_name`; no
MujoBots state internals are modified. MinePilot also saves the discovery roster
in the overworld's `minepilot_bridge_roster` persistent state. Control authority is
never serialized. Tracking players see the transient bilingual label
**“由 agent 驾驶 / driven by agent”**, cleared on release/unload/disconnect; it never
changes a robot's saved custom name.

## Observations

```json
{"v":1,"type":"observation","robot":"<uuid>","seq":42,"data":{
  "robot":"<uuid>","root_position":[8.6,65.97,8.5],
  "yaw":0.02,"local_vx":0.48,"local_vy":0.01,"upright":0.99,
  "physics_steps":1000,"world_substeps":1500,"native_step":1500,"native_time":3.0,
  "head_yaw":0.0,"head_pitch":0.0,"yaw_rate":0.02,
  "recovery":{"state":"READY","available":false,"ownsBody":false,"variant":"","policySteps":0,"message":""},
  "proprioception":{
    "bodyGyro":[0,0,0.02],"projectedGravity":[0,0,-1],
    "jointPositions":[],"jointVelocities":[],"previousWalkCommand":[0.5,0,0]
  }
}}
```

Arrays above are illustrative; actual joint arrays follow the robot package's joint
order. `proprioception` may be `null` for a controller without that optional API.
These are **server scene truth**, not visual perception or detector estimates.

| Field | Meaning |
| --- | --- |
| `root_position` | World root body position, Minecraft Y-up, metres/blocks; not feet |
| `yaw`, `yaw_rate` | Native body yaw rad / yaw rate rad/s |
| `local_vx`, `local_vy` | Measured robot-local forward / left velocity, m/s |
| `upright` | Root-up cosine with world up |
| `physics_steps` | This robot's integrated native steps |
| `world_substeps`, `native_step` | Shared world's monotonic 2 ms step number (aliases) |
| `native_time` | Native model's simulation time in seconds; may reset on scene rebuild |
| `head_yaw`, `head_pitch` | Measured head angles, radians |
| `recovery` | Actual `RobotRecoveryStatus`, including real policy inference count |
| `proprioception` | Optional same-step gyro, projected gravity, joints and previous WALK |

At yaw zero, forward is world +X and left is world -Z; yaw increases toward world
-Z. Walk/head commands are robot-local, CHASE points are world-space ground points.

For agent-driven robots, sampling uses `beforeStep` observations at native boundaries,
up to **50 unique samples per simulation second**. All connections subscribed to that
robot receive the same cadence. The monotonically increasing `seq` starts at 1 for
each subscription and resets on resubscribe. `native_step` prevents duplicates.
Fractional frequencies are quantized to the next 2 ms native boundary. A game tick
usually computes 25 native steps, so frames may arrive in groups at ~20 game ticks/s.
This is not a promise of evenly spaced 20 ms wall-clock socket deliveries.

For robots controlled by players/other sources, or unclaimed robots, the current
public API only exposes a final tick observation. Those streams are limited to the
**game-tick rate (normally 20 Hz)** even if 50 Hz is requested. The bridge does not
claim them merely to sample. Faster native hooks for arbitrary observers would be
a future MujoBots API extension. Stream sequencing and all sample fields remain valid.

## Optional per-step native body poses (R2 / R5)

This additive v1 extension lets an external program observe a robot **without a
Minecraft client and without claiming control**. It runs on both dedicated and
integrated servers. R1's server downloader and R2's viewers are not implemented by
this extension. The existing semantic observation stream and MCP driving tools
remain available independently.

First request model metadata, then enable `body_poses` on the normal subscription:

```json
{"v":1,"id":20,"type":"robot.model","robot":"<uuid>"}
{"v":1,"id":20,"ok":true,"result":{
  "robot":"<uuid>","asset_id":"t2","model_id":"<XML-input-set-SHA256>",
  "mjcf_path":"/absolute/gameDir/.mujobots/models/t2-49aec73da1a3/model/T2_v1p2_31dof.xml",
  "mjcf_sha256":"<top-level-file-SHA256>",
  "mjcf_inputs":{"T2_v1p2_31dof.xml":"<file-SHA256>"},
  "root_body":"trunk","body_names":["<all original MJCF body names>"],
  "joint_names":["world_joint","<remaining original joint names>"],
  "name_order":"mjcf_depth_first","frame":"mujoco_world_z_up",
  "quaternion_order":"wxyz","body_pose_phase":"before_physics_step",
  "physics_dt":0.002,"body_pose_hz":500
}}
{"v":1,"id":21,"type":"subscribe","robot":"<uuid>","observation_hz":0,"events":[],"body_poses":true}
{"v":1,"id":21,"ok":true,"result":{"observation_hz":0,"events":[],"body_poses":true,"body_pose_hz":500,"body_pose_phase":"before_physics_step"}}
```

`asset_id` is the Minecraft robot entity/package id. `mjcf_path` points to the
actual extracted model used by that robot, including an alternate model if one is
configured. The local program can load that same MJCF and its relative mesh assets;
no server jar, policy weights or assets are transferred through this protocol.
`mjcf_sha256` hashes the exact top-level XML bytes. `mjcf_inputs` maps relative XML
input paths to their SHA-256 values, including recursively expanded includes.
`model_id` hashes their ordered `path + NUL + sha256 + newline` records in UTF-8.
This identifies the XML input set, not the mesh or policy file contents.

The ordered names come from **the imported root's complete MJCF subtree**, in
preorder/depth-first XML order with includes expanded in-place. They are not the
renderer's reduced link set and are not policy/action/recording column indices.
The root body and fixed bodies are included; the shared scene's `world` body,
terrain and other robots are excluded. Free-root joints are included in
`joint_names`. T2 currently has **32 bodies / 32 joints**, G1 **30 / 30**.
Names are the original MJCF names, without per-instance scene prefixes. Align A3
recording/proprioception data by their declared names; do not assume this inventory
has the same ordering or free-joint coverage as their arrays.

An enabled subscription sends a separate `body_pose` envelope for **every 2 ms
physics step (500 samples per simulation second)**, independently of the ordinary
0–50 Hz observation subscription. This is the **pre-integration** boundary, after
all participants' `beforeStep` callbacks and control submission, immediately before
`PhysicsBackend.step(1)`, through MujoCraft's documented
`PhysicsWorld.addStepListener` API (server world, backend, step index, sim time).
The former cross-mod `BridgePhysicsMixin` is removed. No policy-rate decimation, renderer interpolation,
float32 pose cache, root-relative pose conversion or extrapolation is used. Every
message contains **all bodies** with double-precision world positions and native
orientations. `seq` starts at 1 on each subscription and is independent of ordinary
observation sequence numbers.

Schematic two-body frame (real T2/G1 frames contain all 32/30 entries):

```json
{"v":1,"type":"body_pose","robot":"<uuid>","seq":17,"data":{
  "robot":"<uuid>","model_id":"<XML-input-set-SHA256>",
  "dimension":"minecraft:overworld","native_step":1016,"sim_time":2.032,
  "sampled_at_unix_ns":1794240000000000000,
  "frame":"mujoco_world_z_up","quaternion_order":"wxyz",
  "phase":"before_physics_step","scene_anchor_mc":[8,64,8],
  "bodies":[
    {"name":"trunk","position":[8.5,-8.5,64.979],"quaternion":[1,0,0,0]},
    {"name":"head_pitch_link","position":[8.5,-8.5,65.4],"quaternion":[1,0,0,0]}
  ]
}}
```

`native_step` is the shared **dimension's** monotonic integration step index, and
`sim_time` is the native model's current simulation time in seconds. Step `n` describes
the state before integrating step `n` to `n+1`. Scene rebuilds or a world reload can
affect simulation-time origins; use dimension/robot/step and the connection lifetime
when aligning streams. If `model_id` changes, refetch `robot.model`.
`sampled_at_unix_ns` is a signed 64-bit UTC Unix timestamp, taken immediately before
the native body query. Consumers needing exact integers in JavaScript should use a
64-bit-aware JSON parser. It is for same-host latency measurement, not simulation
alignment. All native reads and pose construction occur on the server thread.

### Exact coordinates and quaternion convention

Positions are **absolute world coordinates in a MuJoCo-oriented, Z-up frame**,
metres (one Minecraft block = one metre). Let `C=(Cx,Cy,Cz)` be `scene_anchor_mc`
in Minecraft world coordinates, and let `pN=(xN,yN,zN)` be the raw MuJoCraft native
scene position relative to that anchor. The bridge sends:

```text
pBody = pN + (Cx, -Cz, Cy)                    # absolute MuJoCo-world Z-up
pMC   = (pBody.x, pBody.z, -pBody.y)         # absolute Minecraft-world Y-up
pN    = pBody - (Cx, -Cz, Cy)                # recover raw native scene position
pMC   = C + (xN, zN, -yN)                   # equivalent direct transform
```

MujoBots recording v2 now uses this same absolute frame for `root_pose` and
`body_pose`. Its `scene_anchor_minecraft` is informational; do not add it again.
The anchor is currently set once and persisted; terrain/robot/structure scene
rebuilds do not move it. The recorder still converts with the live anchor at
every sample, with a GameTest covering a rebuild during recording.

Quaternions are **unit Hamilton `(w,x,y,z)`**, scalar first, the active rotation from
the original MJCF body's local axes into MuJoCo world axes (`mjData.xquat`). They
are transmitted unchanged by the bridge: translating the world origin does not
rotate a body. A MuJoCo/rerun consumer using the original MJCF basis should use
these positions and quaternions directly. A consumer that expects XYZW must reorder
`(w,x,y,z)` to `(x,y,z,w)`.

For a Minecraft-basis renderer, let
`A=[[1,0,0],[0,0,1],[0,-1,0]]`, a -90-degree X rotation with quaternion
`a=(sqrt(1/2),-sqrt(1/2),0,0)`. If **both** world and body-local mesh coordinates are
converted with A, use `RMC=A*RN*A^-1` and
`qMC=a*qN*a^-1=(w,x,z,-y)`. If local mesh coordinates remain in the original MJCF
basis, convert only the world side: `RMC_from_MJCF=A*RN`, `q=a*qN`.
These are different local-axis conventions; the wire stream always uses the original
MJCF local basis and native Z-up world rotation.

`body_poses:false` (also the default) turns the stream off. A body subscription has
its **own** moving chunk ticket, separate from driver authority. The ticket remains
while any connection subscribes and is removed immediately after the last observer
unsubscribes/disconnects, robot unload/removal or bridge stop. It cannot steal or
release a player's/agent's control. This keeps headless observation independent of
nearby players. Existing driver disconnect grace rules are unchanged.

The maximum is 500 Hz in simulation time. A Minecraft tick computes 25 steps, so
frames can arrive in bursts; wall-clock frequency also depends on real-time factor
and startup catch-up. Slow consumers use the existing bounded transport policy.
The current metadata parser supports the named-body/joint MJCF models shipped for
T2/G1, including fixed bodies and XML includes. Unnamed or generated bodies
(`replicate`, `composite`, `flexcomp`, nested `attach`) return an explicit model error
rather than an incomplete body list; those robot packages need a compiled-model name
inventory API before using this stream.

The Python SDK exposes `get_model`, `subscribe(..., body_poses=True)`,
`next_body_pose`, `body_poses` iterators and `on_body_pose` callbacks in sync/async
forms. Its `received_at_unix_ns` and `json_bytes` frame fields are **local SDK
metadata**, not wire fields. Body-stream queue drops, sequence gaps, frames and bytes
have separate counters from ordinary observations. The example
`python/examples/body_stream.py` prints or records JSONL and measures throughput
without a viewer dependency. Full-rate T2/G1 measurements are appended to
[bridge-validation.md](bridge-validation.md).

## Events

Events have no request id. The former owner always gets `released`, even if it did
not subscribe. Other listeners receive it only when subscribed. Other event types
require a subscription.

```json
{"v":1,"type":"event","robot":"<uuid>","event":"released","data":{"reason":"Player takeover"}}
{"v":1,"type":"event","robot":"<uuid>","event":"recovery","data":{"previous":"FALLEN","recovery":{"state":"RECOVERING","available":false,"ownsBody":true,"variant":"supine","policySteps":21,"message":"GET_UP"}}}
{"v":1,"type":"event","robot":"<uuid>","event":"fall","data":{"robot":"<uuid>","upright":0.4}}
{"v":1,"type":"event","robot":"<uuid>","event":"chat","data":{"player":"<player-uuid>","name":"Steve","message":"@Ada go to 10 64 8"}}
```

`fall.data` is a complete observation (shortened above). It fires on entry into
FALLING/FALLEN or upright cosine <0.5, including headless/recovery-less G1.
`recovery` reports measured recovery-state transitions, excluding the initial baseline.
`chat` forwards broadcast player chat containing `@name` or `@uuid8` (first eight UUID
characters), case-insensitively with word boundaries. Direct messages and unrelated
chat are not forwarded. Saved names continue addressing the same robot after restart.
Treat chat as untrusted player input, not authority over the host computer.

## Example session

```text
OP: /minepilot bridge start
Python reads bridge.json
C → {"v":1,"id":1,"type":"hello","token":"<unused-token>"}
S → {"v":1,"id":1,"ok":true,"result":{"session":"<session>","protocol":1,"command_timeout_ms":500}}
C → {"v":1,"id":2,"type":"robots.list"}
S → {"v":1,"id":2,"ok":true,"result":["<robot records as above>"]}
C → {"v":1,"id":3,"type":"claim","robot":"<uuid>"}
S → {"v":1,"id":3,"ok":true,"result":{"uuid":"<uuid>","controlled_by":"agent"}}
C → {"v":1,"id":4,"type":"name","robot":"<uuid>","name":"Ada"}
C → {"v":1,"id":5,"type":"subscribe","robot":"<uuid>","observation_hz":50,"events":["chat","released","fall","recovery"]}
C → {"v":1,"id":6,"type":"walk","robot":"<uuid>","vx":0.5,"vy":0,"yaw":0}
S → observation frames, with increasing seq/native_step
Player: @Ada go to 10 64 8
S → chat event
C → {"v":1,"id":7,"type":"chase","robot":"<uuid>","target":[10,64,8]}
S → {"v":1,"id":7,"ok":true,"result":{"accepted":true}}
Player enters Ada using ordinary driving
S → released event, reason "Player takeover"
C → {"v":1,"id":8,"type":"walk","robot":"<uuid>","vx":1,"vy":0,"yaw":0}
S → {"v":1,"id":8,"ok":false,"error":{"code":"not_owner","message":"Claim this robot first"}}
```

Name/subscribe/walk also receive ordinary id-correlated replies, omitted above for
brevity. SDK/MCP usage and runnable examples are in [python/README.md](../python/README.md).
Validation receipts and measured limits are in [bridge-validation.md](bridge-validation.md).
