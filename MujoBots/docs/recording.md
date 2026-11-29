# Trajectory recording (A3)

MujoBots records installed live robots in the server's shared MuJoCo scene without requiring
MinePilot. Commands require permission level 2:

```mcfunction
/mujobots record start
/mujobots record stop
/mujobots record list
/mujobots record start @e[type=mujobots:robot,nbt={robot:"g1"},limit=1,sort=nearest]
/mujobots record stop <entity-uuid>
```

Start/stop accept ordinary entity selectors, including multiple robots. Without
one, they choose the nearest `ControllableRobot` implementing `PhysicalRobot`
within 64 metres. Recording observes the existing driver; it never claims
control or changes commands. `list` shows active recordings across dimensions
and buffered exports awaiting retry after an I/O error. Collection begins only
on an explicit start command; nothing is uploaded.

Files live under the world save root, including recordings in other dimensions:

```text
<world>/mujobots/recordings/t2-<uuid8>-<yyyyMMdd-HHmmss>.npz
<world>/mujobots/recordings/t2-<uuid8>-<yyyyMMdd-HHmmss>.meta.json
```

The filename prefix and `robot_type` are the registry robot id (`t2`, `g1`, or
another pack-defined id), not the shared entity type. Timestamps are UTC; repeated starts in one second add
`-2`, `-3`, etc. The archive contains C-order, little-endian NPY v1.0 arrays.
Numeric arrays are 2-D; static name vectors are 1-D fixed-width NumPy Unicode
(`UTF-32 LE`, `<U...`), without objects or pickle. Java needs no new dependency.

A recording stops at 30,000 frames, 600 simulation seconds or its conservative
128 MiB memory budget, whichever comes first. Limits apply per robot. Stop,
entity unload and server shutdown flush the buffer. Sampling performs no disk
I/O; export is synchronous at stop, including an automatic cap, and can pause
the server during compression. Files are staged as `.tmp`; readers should open
the pair after both final files exist. A write failure retains the buffer and
logs the error; `/record stop` retries the same export.

## Sampling, names and coordinates

Samples describe the **pre-integration control boundary**, after selecting the
new action and requested WALK command. WALK and SONIC infer every ten 2 ms
native steps (50 Hz), across Minecraft tick boundaries. T2 recovery preparation
and protection use their 50 Hz control boundaries. The optional G1 AMP controller is
30 Hz with actual 16/17-native-step spacing. `time` and `native_step` retain that
spacing, including handoffs; `control_rate` is the nominal WALK/SONIC rate.
Data-driven `policy` robots sample their own declared control boundaries;
`control_rate` comes from `policy.json` (K1 and Go1: 50 Hz). Their raw actions
are permuted from action-joint order into the same sorted joint axis, padding
non-action joints with zero. They have no reference clip or recovery policy.

Format v2 orders `joint_names`, `body_names` and `foot_names` by **unsigned UTF-8
bytes, lexicographically**, with no locale, case folding or Unicode normalization.
The same name vectors appear in both NPZ and JSON and must agree. Native qpos,
qvel and body poses are queried by these sorted names. The exporter permutes
controller actions from their original layout to the sorted joint order. It
does not change MJCF, controller, policy or rendering order. Matching joint
names therefore line up across models and future hardware imports.

Poses use **absolute right-handed Z-up world coordinates**, matching MinePilot's
`body_pose` stream (`coordinate_frame: "mujoco_world_z_up"`),
with body-to-world quaternions in **WXYZ** order. They are native double-precision
state/FK, without rendering interpolation or float-packed network poses.
`scene_anchor_minecraft` stores the initial absolute Minecraft anchor as
informational provenance; **do not add it to these poses**:

```python
mc_xyz = mj_xyz[[0, 2, 1]] * [1, 1, -1]
```

The shared anchor is currently established once and persisted. Adding/moving
robots or structures and terrain-window rebuilds do not change it, so these
rebuilds did not cause an origin jump in the previous scene-relative format.
The exporter now adds the **live** `(Cx, -Cz, Cy)` at every sample to make the
coordinate convention independent of that implementation detail. A GameTest
forces a scene rebuild during recording and checks absolute origin, continuous
positions and ten-step sample spacing. This amends unreleased v2 in place.

`root_pose` is the free-root body frame, not inertial COM. `qpos`/`qvel` contain
scalar hinge joints, excluding the free root. Each seven-value group in
`body_pose` is a body frame in the same absolute world coordinates as the root.

`foot_wrench` measures force **on each foot subtree from static Minecraft terrain**.
It starts with `contactWrenchBetween(foot, "world")` and subtracts contacts with
entity `PhysicsParticipant` roots and MujoCraft free structures: MuJoCo's `world`
subtree also contains those dynamic objects. Custom non-entity participants
cannot be enumerated by this exporter. Pending entities absent from the compiled
scene contribute no contact. Each foot's force is world XYZ in N; torque is world
XYZ in N m about its **inertial COM**, including the contact moment arm. This is
the preceding solved 2 ms contact wrench, evaluated about the current boundary
COM, rather than a 20 ms average or impulse. Gravity, actuator forces and joint
constraints are excluded.

## Arrays

`N` = frames, `J` = joints, `B` = bodies, `F` = feet. T2 has 31 joints, SONIC G1 29.
`K` below is the longest name's Unicode code-point count (at least one), computed
separately for each name vector.

| Array | Shape | dtype | Unit / meaning |
|---|---|---|---|
| `time` | N × 1 | float64 | Shared scene simulation seconds, potentially starting above zero |
| `native_step` | N × 1 | int64 | Shared scene native step before integration |
| `root_pose` | N × 7 | float64 | XYZ metres, WXYZ unit quaternion |
| `qpos` | N × J | float64 | Joint angles, rad, sorted `joint_names` order |
| `qvel` | N × J | float64 | Joint angular velocities, rad/s, same order |
| `action` | N × J | float32 | Joint-aligned policy output; dimensionless except AMP absolute targets in rad |
| `action_valid` | N × 1 | int64 | 1 = exposed network action; 0 = unavailable, zero padded |
| `walk_command` | N × 3 | float64 | Requested local forward m/s, left m/s, yaw rad/s |
| `foot_wrench` | N × 6F | float64 | Sorted `foot_names`; Fx Fy Fz Tx Ty Tz, N and N m |
| `recovery` | N × 1 | int64 | Index described by `recovery_codes` |
| `policy` | N × 1 | int64 | Index into `policy_names` |
| `body_pose` | N × 7B | float64 | Sorted `body_names`; XYZ metres and WXYZ for each body |
| `reference_id` | N × 1 | int64 | Index into `references`; -1 when no known reference is tracked |
| `reference_frame` | N × 1 | float64 | Unwrapped fractional clip frame used for this inference; -1 when absent |
| `joint_names` | J | `<UK` | Static, unqualified joint names; same vector as JSON |
| `body_names` | B | `<UK` | Static, unqualified body names; same vector as JSON |
| `foot_names` | F | `<UK` | Static, unqualified foot body names; same vector as JSON |

WALK actions are zero in joints their policy does not actuate. Recovery and
SONIC actions are reordered from their policy conventions. These are controller
outputs before target scaling and startup/transition blending; they are not all
joint-position commands. `G1_AMP_TARGET_RADIANS` identifies absolute policy joint
targets. `action_valid=0` covers preparation/protection without a neural output.
WALK is the requested command, before smoothing and motion-rule vetoes.
Optional ball-skill action semantics are owned by the installed provider.

## Metadata

Every exported top-level field and nested table is described here. The mod emits
`source: "sim"`; `"real"` is reserved for future hardware-log importers, which
must explicitly convert units and coordinate conventions. A source label alone
does not implement such an importer.

| Field | Meaning |
|---|---|
| `schema` | `mujobots.recording.v2`; identifies the complete array/metadata contract |
| `format_version` | Integer 2; new incompatible layouts require a new version |
| `source` | `sim` for this exporter; `real` reserved for imported hardware logs |
| `reference` | Reference descriptor at the **first recorded frame**, or explicit JSON null; empty recordings also use null |
| `references` | Per-file dictionary of reference descriptors without `frame_offset`; use `reference_id` and `reference_frame` for every frame, including clip changes |
| `robot_type` | Pack registry robot id, e.g. `t2`; entity type is always `mujobots:robot` |
| `entity_uuid` | UUID of the recorded entity |
| `dimension` | Minecraft dimension identifier |
| `mod_version` | MujoBots mod version from Fabric metadata |
| `model_source` | Selected provenance fields copied from the robot manifest, as detailed below |
| `model_path` | Portable path below the mod's `assets/mujobots` root, e.g. `robots/t2/model/T2_v1p2_31dof.xml`; never a user's extraction/home path. `model_file_sha256` identifies the actual plant; an external alternate plant requires `--model` if it differs from this bundled locator. Legacy absolute paths remain readable. |
| `model_file_sha256` | SHA-256 of that actual MJCF file; can differ from the standard manifest for an optional alternate model |
| `physics_step` | Native timestep in seconds: 0.002 |
| `control_rate` | Nominal controller rate in Hz: T2/G1/K1/Go1 50; policies derive it from `policy.json`. Actual sample spacing is in `time`/`native_step` |
| `sampling` | Human-readable control-boundary and cadence convention |
| `joint_names` | Sorted joint axis, duplicated inside NPZ |
| `body_names` | Sorted body axis, duplicated inside NPZ |
| `foot_names` | Sorted foot axis, duplicated inside NPZ |
| `name_order` | Description of unsigned UTF-8 byte sorting and action permutation |
| `root_body` | Unqualified free-root body name |
| `scene_anchor_minecraft` | Initial scene anchor, absolute Minecraft XYZ metres, informational only |
| `coordinate_frame` | `mujoco_world_z_up`: absolute world XYZ, Z up; MC = (x, z, -y) |
| `quaternion_order` | `wxyz`, body-to-world Hamilton unit quaternion |
| `coordinates` | Pose origin, basis, quaternion and body-frame conventions |
| `contact_measurement` | Exact contact selection, sign, torque origin and timing convention |
| `action_convention` | Policy output order, scaling/blending boundary, units and validity convention |
| `start_real_time` | Start command's ISO-8601 UTC wall-clock time |
| `stop_real_time` | Stop/cap/unload/shutdown ISO-8601 UTC wall-clock time; retained on export retry |
| `timestamp_timezone` | `UTC`, also used for the filename timestamp |
| `frame_limit` | Effective maximum buffered frames after applying the memory budget |
| `memory_limit_bytes` | Per-recording buffer budget: 134217728 bytes |
| `recovery_codes` | READY=0, FALLING=1, FALLEN=2, PREPARING=3, RECOVERING=4, VERIFYING=5, FAILED=6 |
| `policy_names` | Dictionary indexed by each frame's `policy` value |
| `fields` | Entry for **every NPZ array**, each with `shape` (actual dimensions), `dtype` (NumPy-compatible), `unit`, and `description`; name-vector shapes are static axes, not N-frame axes |
| `stop_reason` | `command`, `cap`, `robot_unload`, `server_stop` or `sampling_error` |
| `frame_count` | Number of recorded frames, N |

`model_source` preserves whichever of these keys exist in the robot manifest:
`robot` (source robot identity), `model` (bundled MJCF resource),
`sourceModelSha256` (manifest model hash), `sourceCommit` (upstream source commit),
`sourcePolicySha256` (source policy hash), `weightsRevision` (weights revision),
and `physicsAdaptation` (description of physical adaptations).

A G1 SONIC reference descriptor contains:

| Reference field | Meaning |
|---|---|
| `kind` | `g1_reference` |
| `name` | Actual active packaged clip, including automatically selected WALK/stand clips |
| `frame_offset` | Unwrapped fractional source-clip phase used by the first recorded inference; excluded from dictionary entries because every frame has `reference_frame` |
| `fps` | Source clip frames per second |
| `loop` | Whether sampling wraps this phase through the clip |

The descriptor is captured **before** the controller advances to its next phase.
T2, K1, Go1 and an active G1 AMP policy have no such clip reference, so their descriptor
is null and reference array sentinels are -1. Phase and clip identity prepare
reference-versus-execution comparisons; this format does not yet export the
tracker's separately blended/heading-anchored reference qpos or compute tracking
errors. Those belong to B1b.

## Python loading and independent model check

`MinePilot/python/minepilot/recording.py` uses NumPy and the standard library and
is independent of the network client. With `MinePilot/python` on the import path:

```python
from minepilot.recording import load_recording
import numpy as np

r = load_recording("t2-01234567-20261110-120000.npz")
t = r.time[:, 0] - r.time[0, 0]
print(r.joint_names, r.qpos.shape)
root_travel = r.root_pose[-1, :3] - r.root_pose[0, :3]
feet = r.foot_wrench.reshape(len(r), len(r.foot_names), 6)
print(root_travel, np.mean(feet[:, :, 2], axis=0), r.meta["source"])
```

The reader checks v2 names against metadata and byte order, and aligns numeric
axis widths. Legacy `mujobots.recording.v1` files still load in their original
stored order, with name vectors derived from metadata and unavailable reference
arrays filled with -1. Legacy joint arrays and metadata are not reordered;
use the returned name vectors when matching an old recording to v2 data.
The loader normalizes legacy v1 and pre-amendment v2 **pose translations** to
the bridge's absolute frame when their metadata contains an anchor but no
`coordinate_frame`. Orientations, joint arrays and provenance stay unchanged.
`resolve_model_path(meta, asset_root=...)` resolves the new portable model locator;
it still accepts legacy absolute paths and an explicit model override.

```sh
.tools/exporter-venv/bin/python -I scripts/check-recording.py <recording.npz> --output /tmp/check-recording.json
.tools/exporter-venv/bin/python -I scripts/check-recording.py <recording.npz> \
  --model hf-assets/robots/t2/model/T2_v1p2_31dof.xml
.tools/exporter-venv/bin/python -I scripts/check-recording.py <recording.npz> \
  --asset-root build/resources/main/assets/mujobots
```

The checker verifies the MJCF hash, creates an independent `MjModel`, writes
root and joint qpos **by name**, calls `mj_forward`, and compares all root/body
poses in recorded name order. Maximum position and sign-invariant quaternion
component errors must be at most 1e-9. Name vectors are not numeric finite-value
tests. This verifies FK/export fidelity, not forward dynamics replay.
Portable paths default to `build/resources/main/assets/mujobots`; old absolute
paths still resolve directly. Supplying `--asset-root` makes the check portable
to another extraction of the same assets, with SHA-256 always enforced.
For absolute v2 files the checker uses the informational anchor to reproduce
the source scene's numerical origin during FK, then converts computed poses
back to absolute coordinates for comparison. This avoids extra float64 rounding
from recursively evaluating a kinematic tree in a different origin at large
GameTest world coordinates. The `1e-9` threshold is unchanged.

For data-driven K1/Go1 policies, `minepilot policy check <pack> --states
states.json --recording recording.npz` also compares the GameTest inference
dump with independently reconstructed Python observations/actions/targets,
then pairs A3 samples by native step. This is a policy parity check, distinct
from the FK check above. See [robot-packs.md](robot-packs.md#policy-format-1).

## Reusing recordings

R5 can treat one explicit start/stop file as one LeRobot episode. The future
exporter must choose and document a common state/action contract across sim and
hardware; this change does not implement that exporter.

| LeRobot concept | Recording mapping |
|---|---|
| `observation.state` | Use `qpos[i]` as the shared joint state in `joint_names` order; optionally append named qvel/root/contact features with their recorded units and availability |
| `action` | For a semantic WALK dataset, use `walk_command[i]` with forward/left/yaw units. For a policy-output dataset, use `action[i]` only where `action_valid=1`, retaining `policy_names` and its units/scaling contract |
| `timestamp` | `time[i,0] - time[0,0]` in seconds; use measured spacing rather than assuming 50 Hz for every producer |
| `episode` / `episode_index` | Assign one episode per file; retain `entity_uuid`, `robot_type`, `source`, model provenance and start/stop identity as episode metadata |
| Reference/task annotation | Retain the reference dictionary and per-frame identity/phase for later B1b alignment; preserve the source label when combining sim and real episodes |

A LeRobot joint-position action normally has units of radians: dimensionless
WALK/SONIC network outputs must not be relabelled as joint targets. Scaling,
default posture and startup blending must be defined by a future exporter; the
current raw action alone does not encode every blended PD target. Choose a
common named joint subset across robots/hardware, and keep sim-only truth
features explicit rather than inventing hardware observations.

## Verification

Java tests cover NPZ matrices/Unicode vectors and UTF-8 name/value permutations.
The Python tests read a tiny **Java-written** NPZ fixture and exercise v2 names,
source/reference metadata and legacy v1 loading. Default MujoBots GameTests
record 10 s T2 WALK and 30 s G1 WALK, checking frame counts, finite numeric
arrays, ten-step spacing, terrain contact, movement, sorted actions and reference
phase. Fixture setup first drains Minecraft's chunk tasks until the spawn
position is entity-ticking, then spawns through the normal entity lifecycle;
a FULL/forced chunk alone can still have a HIDDEN entity section. All three
recording GameTests then wait for 1,000 actual native steps and
three consecutive physics/policy advances before starting, so asynchronously
forced chunks cannot consume the recording interval before the robot ticks.
The recorder's server-thread `frameCount(entity)` reports actual buffered samples.
T2/G1 stop at 500/1,500 samples; the rebuild test edits terrain after 100 samples
and stops after 200, verifying that rebuilding and further samples both occur
after the edit. Existing assertions, numeric tolerances and overall tick limits
(T2 290, G1 690, rebuild 200) are unchanged. Temporary forced chunks are released
on completion, callback failure or the final poll before a normal timeout.
Run `./gradlew test` and, separately, `./gradlew :runGametest` normally.

Counts, independent-model errors and default-suite reports are archived in
[`docs/evidence/recording/verification.json`](evidence/recording/verification.json).
