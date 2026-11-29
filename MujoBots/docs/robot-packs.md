# Robot packs (format 1)

## Remote UI

Existing format-1 packs need no changes for the remote panel. The server derives
its default control descriptors (`id`, `min`, `max`) from the selected entity's
`RobotCapabilities` and typed `FootballCapabilities`, including the entity's
motion-profile provider and current server speed limits. This is not a fixed
per-model menu: absent head joints, recovery or football actions do not appear.
The client cannot enable controls by editing its own pack.

`remote.RemoteControls` is the presentation boundary for a future optional
pack-authored layout. No `remote` JSON schema or arbitrary pack command executor
is introduced in this UI-first revision. Any future presentation metadata must
remain a subset of executable controller capabilities, not a grant of authority.

The remote uses an explicit exclusive connection, normalized hold-to-move axes,
bounded head targets, and selected-ball football requests. It never sends root
transforms or native joint/torque overrides. Control is released on close,
disconnect, world/range/item invalidation, or input timeout, and it remains
subject to match rules. UI status and one-shot acknowledgements are server-owned.

Display-only exhibit `robot.json` may declare `"visual": {"from": "<live robot id>"}`.
When that live pack is installed, the exhibit uses its complete visual set
(meshes, named materials and textures) with the exhibit's own baked poses.
Resolution runs once after all packs load. Every borrowed mesh attachment body
must exist in the exhibit's pose body list; an incompatible visual set logs one
warning and falls back to the exhibit's original meshes. Missing source packs
also use those original meshes. This is optional and adds no pack dependency,
live controller, capsule or catalogue entry. Both the normal shader and
portable Iris paths use the same live visual assets, mapped by body name rather
than channel order. Authored `pack-build.json` asset mappings can supply per-ID
`metadata` patches, applied after ID aliases, to preserve this declaration when
regenerating exported manifests.

MujoBots ships a small core, robot data packs and an optional inference library mod. The core owns base controllers,
semantic APIs, entities, the ball and rendering. Packs own robot models, visuals,
policy files, motion references, licences and provenance. The T2 firmware licence
basis is recorded in `packs/t2/assets/mujobots/robots/t2/POLICIES-NOTICE` and its
SHA-256 is pinned by the validator.

## Portability

For local development, an existing robot may declare a `supplements` array of
robot-relative `supplements/<name>/catalog.json` paths. Format
`mujobots-local-supplement` version 1 catalogs pin an image and file hashes;
they must declare `status: candidate-data-only` and `runtime_enabled: false`.
The Java/Python validators verify these inert files without loading models.
They grant no capabilities. `minepilot pack supplements <pack> <robot-id>`
inspects the verified catalog. The explicit
`scripts/build-pack.py --with-local-booster` path creates same-identity local candidates without adding
unreviewed files to normal release builds. See
[local Booster supplements](local-booster-supplements.zh-CN.md).

A pack is a directory containing its manifest, assets, LICENSE/NOTICE and
provenance. The jar produced by `minepilot pack build` is only the wrapper Fabric
needs; the directory and jar are interchangeable for tools.

Players install packs by dropping jars into `mods/`. Developers drop jars or pack
directories into `run/packs/`. The core discovers metadata and never names a
specific pack for installation. The same pack opens outside Minecraft:
`minepilot` reads it for validation and for MuJoCo sim2sim checks.

The supported kinds are:

- `exhibit`: data only, displayed through the catalogue.
- `builtin:*`: controller code in the core, currently T2 and G1.
- `policy`: a generic controller driven by `policy.json`, with registered
  observations, a named ONNX graph and position targets or explicit PD.

## Released content

| Pack | Contents |
|---|---|
| T2 | MJCF, visual meshes/textures, walking and get-up policies |
| G1 | MJCF, visual meshes, SONIC policies, ARDY walking references |
| K1 | Booster K1 MJCF/meshes, B-Human walking and in-walk kick ONNX, policy specification |
| T1 | Booster T1 MJCF/meshes, B-Human walking and in-walk kick ONNX, policy specification |
| Go1 | Unitree Go1 feet-only MJCF/meshes, joystick ONNX and policy specification |
| exhibits | 34 display-only catalogue entries with per-entry licences |
| ONNX Runtime | Java API and macOS ARM64, Linux x86-64, Windows x86-64 natives; MIT |

Robots dribble by walking. Shooting is available when the robot's installed pack
provides a ball skill implementation or motion reference. The semantic API reports the
actual capability, and clients must check it before offering that action.

## Ball Skill SPI

Code-bearing Fabric mods register `dev.mujobots.api.BallSkillProvider` under the
`mujobots:ball_skill` entrypoint. `robotId()` selects the robot and `create(RobotDefinition)`
returns a fresh `BallSkill` per entity. Providers additionally expose `id()`,
`supports(definition)` and typed `capabilities(definition)`. Duplicate
`(robotId, id)` pairs fail discovery; multiple explicitly selected providers can
target the same physical robot. Legacy providers use id `default` and SHOOT only.
Discovery does not instantiate controllers or load their policy data.
A provider for another robot never enables the requested robot's capability.
The definition supplies the selected asset root and controller parameters;
providers use that root and may share immutable assets, not mutable skill state.

`BallSkill` exposes `begin(Handoff)`, `command(forward, left, visible, heading,
speed, preferredFoot)`, `substep(q, dq, orientation, gyro)`, `targets()`,
`lastAction()`, `countdown()`, `policySteps()`, `modeLabel()`, `stop()`,
`save()` and `restore(state)`. Joint arrays follow model joint order; substep
outputs are torques in Nm. Orientation is body-to-world WXYZ and gyro is local
rad/s. Handoff carries live targets and the number of remaining physics substeps
before the next control update, with no fixed dimension or control frequency.
The provider owns observation/action layouts, timing, limits and opaque NBT.
Stopping preserves the targets and phase used to resume locomotion.

T2 advertises shooting only when its base robot and matching provider are
installed. Its semantic control, recovery priority, recording action order and
saved NBT keys are unchanged. Recording mode labels come from the skill.
Saved provider state is retained opaquely when the provider is absent.
The pack CLI continues to build data-only wrappers; code-bearing mods use the
normal Fabric toolchain and are installed through the same development folder.

## Directory layout

```text
<pack>/
  LICENSE
  NOTICE
  provenance.json
  assets/mujobots/packs/<id>.json
  assets/mujobots/packs/LICENSE
  assets/mujobots/robots/<robot>/...
  assets/mujobots/exhibits/<robot>/...
```

There is exactly one pack manifest. `fabric.mod.json` is generated from that
manifest; authors do not need to write it or install Gradle. An existing wrapper
can also be read for compatibility. A manifest has `format: 1`, `id`, `version`,
`name.en`, `robots`, `exhibits`, `files` and a root-relative `provenance` path.
Each robot/exhibit entry has an `id`, `kind` and asset-relative `root` ending in
`/`. Roots are `exhibits/<id>/` or `robots/<id>/`; robot ids are independent of
controller-kind ids, so multiple robots can use the same kind.

## Live robot schema

Each live root contains `robot.json`, format `mujobots-robot`, version `1`:

```json
{
  "format": "mujobots-robot",
  "version": 1,
  "id": "example",
  "kind": "vendor:controller",
  "name": {"en": "Example", "zh": "Example"},
  "category": "humanoid",
  "mjcf": "model.xml",
  "joints": {"profile": "profile.json", "names": "joints"},
  "width": 1,
  "height": 1.4,
  "capabilities": {
    "walk": [-1, 1, 0.5, 1],
    "head": [0, 0, 0, 0],
    "recovery": false,
    "dribble": false,
    "shotSpeed": [1, 1]
  },
  "visual": {"file": "visuals.json", "headBodies": [], "tintMaterials": [], "repeatMaterials": []},
  "parameters": {}
}
```

Walk values are minimum/maximum forward, maximum absolute left and yaw rate.
Optional head values are minimum/maximum yaw and pitch. `head` and `shotSpeed`
may be omitted when those capabilities are absent; they default to no capability,
not invented physical limits. All declared ranges are finite and ordered.
Names fall back to the id. Paths are relative to the robot root; the declared
MJCF is authoritative for native physics and recording metadata. Joint profile
and name-key declarations are consumed by the kind. Width/height set selection
dimensions; live body poses determine rendered attachments.

Builtin kinds also declare `joints.bodies`, `defaults`, `kp`, `kd` and
`policyIndices`: each value is the field name in the declared profile, not a
joint array. The builtin reference-motion kind additionally declares
`actionScale` and `inversePolicyIndices`. Python validation derives the joint
count from the profile's declared name array and policy width from its indices;
it does not assume a particular robot id or profile-key spelling.

The visual file supplies meshes, per-body attachment and material data. Optional
head-body hiding, material tint/repeat sets and number placement are data, not
model renderer subclasses. One renderer preserves both shader and portable
Minecraft render paths.

`materials`, when present in a live visual manifest, is an object mapping material
names to appearance objects (`color`, `metallic`, `smoothness`, optional textures).
Omit it for inline mesh appearances; descriptive text belongs in `materialsNote`.
Both Java runtime and Python pack validation reject a non-object `materials`.
The renderer treats legacy string/absent tables as empty and retains inline mesh
appearance. G1's generated `visuals.json` is a declared pack override so asset
hydration cannot restore the old descriptive `materials` string.

Register `RobotControllerKind` through Fabric's `mujobots:controller_kind`
entrypoint. It declares `id`, `validatePack`, `capabilities`, `create` and optional
`runtimeFailure`. Runtime discovery rejects unregistered kinds; the standalone
packer can validate common metadata for other namespaced kinds without running
their code. Core kinds are implemented entirely in `controller/t2` and
`controller/g1`. Their parameters declare manifest, policy and reference paths;
joint/gain arrays, update rates and saved controller state retain their existing
execution contracts. A plain observation/inference/PD kind uses the same
`RobotController` native callbacks, with no new entity registration.
Kinds implementing the appearance and referee-placement contracts advertise
`supportsAppearance` and `supportsRefereeReset`. MineArena uses those optional features when present. Matches admit walking
robots with team/number name-tag fallback; robots without referee reset retain
their physical positions during setups. Its standalone scenario capsule still
requires the selected football skill.

`RobotController` owns physical callbacks, observation construction, action
timing, gains, recovery/skill handoffs, telemetry and opaque NBT. `RobotEntity`
owns tracked robot identity, entity lifecycle and delegation. Capabilities
combine kind support with installed pack data and optional BallSkill providers.
`NativeBodyController` shares native body state, render frames, double-precision
bounds, pose publication, semantic observation construction and body NBT.
T2/G1 keep their existing policy arithmetic and native query order. Optional
`LocomotionHandoff` owns opaque locomotion checkpoints and target/countdown
handoffs; a controller need not implement it. `RobotDribble` is an optional
reference-motion/ball-plant capability, not a requirement for a walking policy.
T2 rejects a contradictory dribble declaration. G1 rejects recovery/head
declarations and velocity/dribble envelopes without their corresponding references.

## Policy Format 1

The live `robot.json` selects `"kind": "policy"`, names its MJCF and
`"policy": "policy.json"`, and selects
`"joints": {"profile": "policy.json", "names": "joints"}`.
There is no separate policy branch or duplicate configuration in the manifest.
The complete examples are [K1](../packs/k1/assets/mujobots/robots/booster_k1/policy.json)
[T1](../packs/t1/assets/mujobots/robots/booster_t1/policy.json),
and [Go1](../packs/go1/assets/mujobots/robots/unitree_go1/policy.json).

| Field | Contract |
| --- | --- |
| `format`, `version`, `kind`, `id` | `mujobots-policy`, `1`, `policy`, matching robot id |
| `mjcf`, `model_files` | Robot-root-relative MJCF and every file required for native extraction; the list includes the MJCF |
| `joints`, `bodies`, `root_body`, `feet` | Ordered scalar joint/body names, free root and optional contact foot bodies |
| `mass`, `view` | MJCF root-subtree mass in kg for physical interactions; optional first-person body/offset in Minecraft body-local coordinates |
| `default` | Named `keyframe`, ordered `joint_pos`, and root XYZ/WXYZ `root_pose`; Python checks these against the actual MJCF keyframe |
| `control_dt`, `initial_inference` | A positive multiple of 2 ms; `immediate` or `last_substep` of the first control interval |
| `observation` | Ordered `terms` with optional frame-major `history`, or `layout: cyclic_history` with `phase` data; global `clip`, `state_dtype` and fixed-root `imu` |
| Each term | Registered `term`; optional ordered `joints` for joint terms, scalar/vector `scale`, `[min,max]` `clip` and `history` |
| `history` | Positive `length`, `init` = `zeros` or `repeat`; default length 1/zeros; oldest frame first |
| `action` | Ordered output `joints`, scalar/vector `scale`, `offset` and optional pre-scale `bias`, output `clip`, target `filter` and target `dtype` |
| `actuation` | `position` sends targets to declared MJCF actuators; `pd` supplies ordered `kp`, `kd`, `effort` and actuator names |
| `commands` | Ordered `vx`, `vy`, `yaw` with limits in m/s, m/s, rad/s; lateral/yaw envelopes are symmetric |
| `models` | One ONNX `file`, `input`, `output`, `input_shape` (`[width]` or `[1,width]`), optional explicit `output_shape` (`[actions]` or `[1,actions]`) and `input_dtype`/`output_dtype` (`float32`); multi-model trackers belong to B1b |
| `ball_skill` | Optional second model, its observation/action specification, entry/exit envelope, speed range and shared-phase handoff; see cyclic layout below |
| `parity` | Optional root-relative parity fixture, preserved by the pack |
| `reference` | Provenance and independent checker identifier; not executed by the Java controller |

Observation vocabulary:

| Term | Values |
| --- | --- |
| `base_lin_vel` / `local_linvel` | 3 local linear velocities at the declared IMU point |
| `base_ang_vel` / `gyro` | 3 local angular velocities |
| `projected_gravity` | World unit down projected into the body/IMU frame |
| `joint_pos_rel` | Selected ordered joints minus the default pose |
| `joint_vel` | Selected ordered joint velocities |
| `last_action` | Previous clipped policy output, in action-joint order |
| `command` | `vx`, `vy`, `yaw` |

Terms apply scale, clip and term-local history before concatenation; global clip
and frame-major history follow. The final tensor is float32. K1 rounds native
state and its arithmetic to float32 before construction; Go1 uses float64 native
observations then casts the concatenated tensor. The IMU point velocity includes
`omega cross position`; it is not replaced by root-origin or inertial-COM velocity.
The trusted `ObservationTerm` registry admits additional vocabulary without
adding a robot entity or a model-specific controller.

Clipped network output is retained as `last_action`. Targets are
`offset + (action + bias) * scale` on mapped joints, defaults on unmapped joints,
then `targets += filter * (desired - targets)` (default filter 1). Scaling is
float32, as in the references. Cyclic policies use float32 targets/PD and
an explicit per-joint torque envelope. Go1 uses its original MJCF position
actuators (`kp=35`, joint damping 0.5); it does not receive a second Java PD loop.
MJCF actuator control/force limits still apply.

Capabilities are derived from command and optional ball-skill data. A declared
ball skill supplies shooting with its `speed` range; an installed provider takes
precedence. A contradictory `robot.json` declaration is rejected. These policies
supply no recovery or dribble reference.
The existing capsule, remote, selector commands, MinePilot driver/bridge,
shared rendering and A3 recorder use the same generic entity path.
ONNX graph input/output names, fixed shapes and float32 dtypes are checked by
both Java and stdlib Python pack validation. The server creates and validates
the ORT session in native initialization, never lazily in `beforeStep`.
Inference, action-width and non-finite-action failures are terminal for that
robot: hold default targets, zero commands, release control and log once.
`/mujobots list` and bridge observations/rosters report `FAILED` and its reason.
Incompatible saved widths/history, non-finite values or commands outside the
current envelope reset policy history and locomotion with a warning; native
body state is retained. No automatic retry or recovery skill is implied.

Controller history, previous action, targets, commands, counters and cadence
survive NBT restoration. Missing-pack saves retain that state opaquely through
F5's named placeholder behavior.

K1 and T1 use the cyclic layout described below. `booster_k1` and `booster_t1`
are live robots, named Booster K1 and Booster T1 in both languages. Their display
entries use `booster_k1_exhibit` and `booster_t1_exhibit`. Their optional
`visual.from` references reuse the installed live visuals, with original
exported geometry as the standalone fallback; clips always stay original.
These policies continue inferring after a fall and
supply no recovery. Upright flat-ground tests do not establish terrain robustness.

K1 display materials are declared in
[`material-rules.json`](../packs/k1/assets/mujobots/robots/booster_k1/material-rules.json).
The torso shell is silver-white, the head/neck/pelvis/limbs are graphite, the
inset visor and neck collar are glossy black, the ear discs are medium grey,
the feet are rubber black, and the shoulder/hip cap faces carry thin orange
annuli with graphite centres. All colours, metallic and smoothness values are
named material data, resolved by the same native and Iris paths as T2.

Rules run in MuJoCo body-local metres before the RVM1 basis conversion. They
are ordered, first match wins, and select plane half-spaces, normal directions
and 64-sided cylinder/annulus intersections. The exporter clips simplified
triangles on their existing surfaces so a coarse planar cap still gets a
continuous ring. It excludes the upstream `K1logo` display mesh; no wordmark,
logo, photograph, texture or new physical geometry is added. The original
MJCF, collision meshes, policy and masses remain unchanged. Derived meshes
and the rules retain the pack's BSD-3-Clause / Booster Robotics coverage.

Regenerate only the display data and provenance with the existing exporter
environment (the full policy preparation path applies the same rules):

```sh
.tools/exporter-venv/bin/python scripts/prepare-policy-packs.py k1 --visuals-only
.tools/exporter-venv/bin/python scripts/test_policy_visual_materials.py -v
JAVA_HOME=../MujoCraft/.tools/jdk/Contents/Home ./gradlew prepareClientLaunch --no-daemon --max-workers=1
python3 scripts/launch-scripted-client.py --script scripts/checks/k1-materials.json --directory .runtime/k1-material-check --fresh
```

For a focused camera/film regression with and without Iris, including exact
host commands and frame-count checks, see [scripted capture verification](scripted-capture.md).

Go1 uses the exact 48-value reference order: local linear velocity, gyro,
projected gravity, relative joint position, joint velocity, previous action,
command. No observation scaling/normalization/history is added. Input is `obs`,
output is `continuous_actions`, action scale is 0.5, offset is `home`.
Its reference uses 4 ms Euler with eulerdamp disabled; Minecraft uses the shared
2 ms implicitfast scene options. Both retain 50 Hz control. The first update
is the last substep of the first control interval (18 ms versus the reference's
16 ms). The shared scene owns terrain and options; it does not change its
timestep or integrator for a child robot.

Policy pack provenance pins source commits, imported-file SHA-256s,
transformations and conversion versions. K1/T1 cyclic models retain the complete
B-Human release licence; their booster_assets plant/meshes are BSD-3-Clause. Go1 Playground
content is Apache-2.0; each of its five STL files comes directly from Menagerie
unitree_go1 and retains Unitree's BSD-3-Clause notice. No Playground mesh copy
is substituted. Derived visual geometry retains the mesh license.

## Cyclic walk and ball policy

`observation.layout = "cyclic_history"` selects a source-derived 2 ms sensor
filter and 50 Hz oscillator session. The pack supplies the history length,
frequency base/clip, joint limits, velocity change limit/scale, slow-command
thresholds/stop delay, sole body names/offsets and ball clipping limits in
`observation.phase`. This layout requires float32 state/PD and
`action.frequency = true`: the final network output controls frequency and is
not a joint. The action joint order and final frequency channel are shared
between walking and the optional skill; each model retains its own action
scale, bias, offset, clip and target filter.

`ball_skill` declares `model` with the same fixed float32 ONNX signature fields
as `models[0]`, `observation.layout = "cyclic_ball"`, position/velocity/speed
scales, velocity limit and three flags, its own `action`, `entry.distance` and
`hysteresis`, `exit.unseen_seconds`, `speed: [min,max]`, and
`handoff: "shared_phase"`. `robot.json.capabilities.shotSpeed` must agree.
`BallSkill.begin` requests the skill; a visible ball alone never activates it.
The model switches at the next inference boundary when distance/visibility
conditions allow. Phase, frequency, requested targets, velocity filter, history,
old-ball position and cadence survive switching, STOP, ownership changes and NBT.
Optional `approach: {speed, turn_gain, turn_before_angle}` supplies the semantic
SHOOT approach outside the model's entry envelope. It turns toward the sole-relative
ball, walks forward at `speed*cos(angle)` when within `turn_before_angle`, and
clips yaw rate to the robot's walking capability. The installed packs use 0.5 m/s,
1.6 /s and 0.7 rad. This adapter command enters the unchanged walking pipeline;
it stops at model entry, on unseen ball, STOP or ownership release. Inference
traces record that effective command. It is separate from the network contract.
An external provider receives live targets/cadence and owns torque until release;
walking continues observing joint state and resumes from the provider's targets.

The skill is exposed through the same `BallSkill` API used by semantic SHOOT,
MineArena AI, champion `kick()`, MinePilot's SHOOT gesture and commands. The
controller contains no robot-id dispatch. Optional `ballKinematics` carries
world ball velocity in torso-yaw axes and the sole midpoint relative to the root;
existing providers retain their original command contract.

The bundled models come from B-Human `coderelease2026`, commit
`2e3374ba896da8288607f9a1881b876642fe18b8`. Both packs use its walking model
because the in-walk kick expects the same oscillator/history/requested-target
state. The walking and kicking models share phase and requested targets across
their handoff. Model graph batch metadata
is fixed to one; weights/operators are unchanged. Each provenance file records
both imported and derived SHA-256s. Full licence/NOTICE accompany the models:

This product includes software developed by B-Human (http://www.b-human.de).

Walking command envelopes come from the same pinned release's
`Config/Robots/Default/K1/walkingEngine.cfg:9-14` and
`Config/Robots/Default/T1/walkingEngine.cfg:9-14` (`normalWalkSpeed`),
with mm/s converted to m/s and degrees/s to radians/s. K1 forward is
-0.5..1.0 m/s; T1 is -0.5..0.75 m/s. Both declare lateral +/-0.5 m/s and
yaw +/-120 degrees/s. The generator derives both policy and capability
limits from these values. No Nao Devils components are included.

For N action joints, walk input width is `(8+2N)*10+N+12`. Each oldest-first
history frame contains gravity3, gyro3, clipped q-minus-offset N, previous
requested-target-minus-offset N and zeros2. Initial frames repeat q/targets and
gravity; gyro is zero in the older nine. The tail is command3, phase cos/sin2,
filtered velocity N times0.1, previous raw frequency1 and zeros6.

Kick input width is `23+3N`: gravity3, gyro3, sole-centred ballXY times0.1,
heading/pi1, phase cos/sin2, q-relative N, filtered velocity N times0.1,
previous target-relative N, raw frequency1, flags3, planar world ball velocity
in torso-yaw axes times0.1 with z0, heading sin/cos2, requested speed times0.1,
and old ballXY times0.1. Position/velocity planar norms clip to 2 m/2 m/s.
The source uses heading/pi at index8 despite the documentation describing ball-z.
Old-ball position resets for displacement over0.2 m. Frequency feedback retains
the source's historical narrow [-0.5,0.5] clipping; final frequency is1.5 plus it.
The velocity filter runs on every native substep, including non-inference steps.

K1: walk344→13 and kick59→13, with12 leg joints then frequency. T1:
walk365→14 and kick62→14, with waist yaw,12 leg joints then frequency.
Leg order is left hip pitch/roll/yaw, knee pitch, ankle pitch/roll, then right.
Offsets are hip pitch−0.2, knee+0.4, ankle pitch−0.25 rad, others0.
Joint outputs clip to[-2,2] then receive offsets. Arms/head are held at declared
defaults, an adaptation from B-Human's geometric arm controller. Gains and limits
come from the pinned simulated-robot configs. The skill does not move the ball
through scripted forces or teleportation.

Regenerate either cyclic pack with the exporter environment plus ONNX installed:
`python scripts/prepare-cyclic-packs.py T1 --source /path/to/BHumanCodeRelease`
(or `K1`). The script requires the exact pinned checkout and reads source/configs
without importing upstream Python. `--destination` selects a separate pack parent
for evaluation. `prepare-policy-packs.py k1 --visuals-only` regenerates display
data alone.

## Policy Tools

Numerical tools use optional `minepilot[policy]` dependencies: NumPy, MuJoCo
and ONNX Runtime. Pack build/validate still use only the standard library.

```sh
minepilot policy play path/to/pack --vx 0.5 --seconds 10 --record walk.npz
minepilot policy play path/to/pack --viewer
minepilot policy check path/to/pack --states walk.npz -o parity.json
minepilot policy check path/to/pack --states states.json --recording recording.npz
```

The default play profile reproduces shared 2 ms scene options and stone contact
settings in plain MuJoCo. `--reference-physics` uses the pack's reference
options/timestep instead (the check surface is still a flat plane, not a
rough-terrain hfield). `--robot` selects an id in a multi-robot pack.
`check` without `--states` records a rollout itself. It independently reconstructs
the pinned reference observation/target logic, never imports upstream Python,
checks at least 200 states element-wise at tolerance <=1e-5, and rejects
non-finite/mismatched shapes. GameTest JSON includes native states and policy
vectors; pairing A3 checks root pose, qpos/qvel, command and joint-ordered action
at each matching native step. Reports include maximum errors and sample counts.
This is same-state parity, not a claim that 2 ms and 4 ms trajectories coincide.

Commands and items share `RobotRegistry`: installing one pack adds its installed
ids to `/mujobots spawn`, `/mujobots robots` and the MujoBots creative tab.
One `robot_capsule` carries `robot_id` and an owning `robot_pack` hint. Removed
pack capsules do nothing and name the pack to install. Known absent ids use a
small data catalogue for the same hint; a completely unknown id cannot reveal
an undiscovered pack name and reports that the owning pack must be installed.

All live robots use `mujobots:robot`; exhibits remain playback-only entities.
Former per-model registrations and commands are removed without aliases or save
migration. Rebuild worlds made before this unreleased entity-ID change. Pack
remove/save/reinstall preservation applies to the new entity format.

Optional manifest fields:

- `license`: the packaging licence, default `Apache-2.0`.
- `fabric.id` and `fabric.depends`: wrapper identity/dependencies; defaults are
  `mujobots_<pack-id>`, MujoBots >=0.5.0 and Fabric Loader >=0.16.10.
- `jars`: declared nested libraries, each with a root-relative `file` path and
  its own Fabric metadata and licence. The standalone ONNX Runtime mod owns
  its library here; G1 and every policy pack depend on `mujobots_onnxruntime`.
- Robot `mjcf` and `policies`: paths relative to the robot root, with policy
  channel names mapped to filenames. Tools can read them without running inference.

`files[].glob` and `files[].notice` are relative to `assets/mujobots/`.
Every asset, including manifests and notice texts, must match exactly one rule.
Each rule provides `glob`, `spdx`, `holder` and `notice`; source URL/commit fields
record attribution. `**` spans directories; `*` and `?` do not.

`provenance.json` records source URLs, revisions, transformations and the SHA-256
of every file except itself and the generated `META-INF/MANIFEST.MF`. Nested jars
are hashed as complete files. The builder records the actual generated metadata
and versioned manifest bytes in the jar's provenance. It leaves the input
manifest/version unchanged.

## Build and validate

```sh
minepilot pack build path/to/pack -o robot-pack.jar
minepilot pack build path/to/pack -o robot-pack.jar --version 1.2.3
minepilot pack validate robot-pack.jar --ci
```

The pack CLI needs only Python's standard library. In a source checkout, use
`PYTHONPATH=../MinePilot/python python3 -S -m minepilot ...`.
Directory reads omit `.git` metadata and `.DS_Store`.
Build always validates structure, asset coverage, notices, container sanity and
the recorded output hashes before replacing the output. `build --ci` and
`validate --ci` additionally check reviewed licence identifiers/text hashes and
`restricted-assets.json`, the shared digest-only token and whole-file hash policy
checked recursively through nested jars. It declares its SHA-256 algorithm and
fixed public salt without listing the restriction vocabulary. Validation defaults
to CI mode; `validate --runtime` checks the rules used
by the game. Licence coverage and restricted paths, content and hashes are checked on each released
jar. The builder uses sorted entries and fixed timestamps for reproducible bytes.

First-party directories declare fetched input mappings in `pack-build.json`.
After `fetchAssets`, `scripts/build-pack.py` hydrates those inputs, preserves
explicit authored notice overrides, and invokes the same `minepilot pack build`
command. Library declarations provide coordinates, wrapper metadata and exclusion
patterns; Gradle prepares them without pack-specific branches.

```sh
./gradlew build --max-workers=1
./gradlew packJars --max-workers=1
bash scripts/check-release-build.sh
```

### Publish one pack

Build and validate one add-on without building all the content. For example,
Go1 needs the standalone ONNX Runtime pack; neither pulls the Hugging Face
asset cache. Run from `MujoBots/` with all four source checkouts side by side:

```sh
./gradlew go1PackJar onnxruntimePackJar -Pmujobots.packs=none
minepilot pack validate build/libs/mujobots-go1-0.5.0.jar build/libs/mujobots-onnxruntime-1.31.1.jar --ci
```

Use the filenames produced for the selected release, not the examples, if the
versions differ. `-Pmujobots.packs=none` disables implicit development packs,
not the explicitly requested packaging tasks. All public pack sources are present in this release. T2 physics uses the separate local adapter.

Publish each optional content jar as a Fabric add-on for the Minecraft version
and MujoBots release it was tested with. Use the dependencies in its generated
`fabric.mod.json`, and preserve `LICENSE`, `NOTICE`, `provenance.json` and
per-model license files. A CI pass checks the declared content and notices;
it does not itself grant permission to redistribute a model or weights.
Do not distribute `--with-local-booster` variants. They intentionally replace
the corresponding baseline pack at the same mod ID and must not be installed
together. A launcher modpack can reference a tested set of published add-ons;
it is separate from both an individual pack jar and the Python package.

`packJars` builds the discovered pack directories. `verifyNestedJars` checks their
wrapper structure; `verifyReleaseJars` applies the full CI checks. Both run during
`build`, covering the core, sources, all pack jars and nested contents. Public pack source directories can be built with the CLI.
`verifyReleaseGuardSelfTest` uses synthetic digest-policy fixtures for
class/source/doc paths, renamed content and compressed nested content; all five
must be rejected by the shared scanner.
