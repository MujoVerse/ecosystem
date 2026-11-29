# Robot semantic control API

Added for MujoBots 0.4.0. This extends the existing MuJoCraft physics and robot
controllers without a dependency on MinePilot.

For OP commands, the NPZ trajectory format, NumPy loading and independent MuJoCo
kinematic verification, see [Trajectory recording](recording.md). Recording is
implemented entirely in MujoBots and works without MinePilot installed.

MinePilot owns player input, driver sessions, task selection, camera and HUD.
MujoBots owns robot assets, policies, physical state, capability limits and
exclusive control admission. An integration requests semantic actions; it does
not supply a root transform, torque array or native physics handle.

MineArena now owns the block-arena builder, football supervision, rules and
match workflow. MujoBots retains physical robot/ball assets and controllers.
Legacy `footballTask` NBT is retained as opaque data until MineArena migrates it;
MujoBots does not execute scene supervision from that data.

All live robots use one `RobotEntity` implementing `ControllableRobot` and
`PhysicalRobot`. Integrations check capabilities, not model classes.

`RobotRegistry.all()` returns installed `RobotDefinition` entries;
`get(id)` is nullable, `spawn(world,id,feet,yaw)` accepts live robots and
exhibits, and `create`/`spawnLive` admit only live robots before any spawn side
effect. Each definition includes id, kind, owning pack, names, category and
capabilities. The controller SPI and data contract are in
[robot packs](robot-packs.md#live-robot-schema).

`/mujobots spawn` without an explicit yaw faces the command source
(source yaw + 180 degrees). Scripted fixtures that need a fixed orientation
pass yaw explicitly. Capsules also face the player.
Selectors matching no applicable robot report a translated error and return 0.

| | T2 pack | G1 pack |
|---|---|---|
| WALK forward / lateral / yaw rate | Measured package defaults or server overrides | Measured package defaults or server overrides; directional references are still required |
| Head yaw / pitch | ±1.134 rad / −0.349…0.436 rad | none (range 0; `head` is ignored) |
| `shooting` | true when a matching ball skill provider is installed | true when the installed pack provides a shooting reference |
| Recovery | GET_UP policy | not installed: `requestRecovery()` returns false |
| `RobotAppearance` | yes | no |
| `RefereeResettable` | yes | yes |
| `PhysicalRobot` | yes | yes |

K1 (`booster_k1`), T1 (`booster_t1`) and Go1 (`unitree_go1`) use the
same entity and API through the data-driven `policy` kind. Their installed
`policy.json` declares WALK limits. Both B-Human profiles use their documented
training ranges: forward -1..2 m/s, lateral +/-1 m/s, yaw +/-1.5 rad/s.
These are not the release's more restrictive match-time `normalWalkSpeed`.
Official profiles without a published training range use native measured limits.
The audited defaults and evidence are in `motion-speed-limits.json` and
[Speed limits](speed-limits.zh-CN.md). These are command limits;
measured tracking is reported by the 10-second forward/lateral/yaw gates.
Both K1 and T1 include an in-walk kick and explicit referee reset. They have
no recovery, head control or appearance controller in the baseline release. Go1: forward +/-1.5 m/s, lateral +/-0.8 m/s,
yaw +/-1.2 rad/s (pinned training command distribution, not the demo gamepad scale); it supplies no shooting,
recovery or appearance controller; generic policy referee reset is available. Commands, capsules, remote, MinePilot and
bridge select behavior through capabilities.

The authoritative server creates `config/mujobots/speed-limits.json` with one
entry per installed robot/motion profile. `/mujobots speeds` reports effective
limits; `/mujobots speeds reload` atomically validates and applies edits to
existing and new controllers. Forward/lateral use m/s; yaw uses rad/s.
User values may exceed the packaged defaults. They do not retrain a policy,
add missing directional references, alter playback/actuator limits or guarantee
tracking/stability outside the tested range. Invalid files keep the last valid
configuration and are never overwritten. Missing entries are filled without
replacing user-edited or temporarily uninstalled profiles.

| API type | Contract |
|---|---|
| `ControllableRobot` | Capabilities, current source, claim/release, recovery and latest server observation |
| `RobotCapabilities` | Supported velocity/head envelope, SHOOT availability/range, recovery and dribble |
| `RobotControlSource` | Transient server-thread control callbacks and release lifecycle |
| `RobotControlContext` | One native step's observation plus `walk`, `head`, `shoot`, `recover` semantic sinks |
| `RobotObservation` | Robot UUID, world root position, native yaw/yaw rate, local velocity, uprightness, native step/time, head angles and physical recovery status |
| `RobotRecoveryStatus` | READY / FALLING / FALLEN / PREPARING / RECOVERING / VERIFYING / FAILED, request availability, body ownership and actual policy inference count |
| `RobotCommandRules` | Scenario rules gate motion and ball tasks for every source at the final execution boundary; recovery retains priority |
| `BallObservation` | Same-step MC scene ball position/velocity; not a camera detector result |
| `RobotAppearance` (optional) | Returned by `RobotEntity.appearance()` when supported: `appearance(rgb, number)`, `bodyColor()`, `playerNumber()` |
| `RefereeResettable` (optional) | Returned by `RobotEntity.referee()` when supported: `refereeReset(feet, yaw)` |
| `RobotDribble` (optional) | Returned by `RobotEntity.dribble()` when supported; reference selection/steering and optional plant control |
| `PhysicalRobot` (optional, trusted, unstable) | Native-body view for same-JVM integrations; see below |
| Client `RobotViewHooks` | Optional registered predicates (any robot entity) for hiding the first-person robot head |
| `BallSkill`, `BallSkillProvider` | Trusted pack-mod SPI for robot-keyed ball interaction, opaque state and joint-ordered torques/actions; see [robot packs](robot-packs.md#ball-skill-spi) |
| `LocomotionHandoff` (optional) | Opaque controller checkpoint and, when supplied, target/countdown handoff; plain controllers are not required to implement it |

A successful `claimControl(source)` zeros the previous WALK/SHOOT request.
A second source cannot steal a claim; scene controllers use the same explicit
release and claim lifecycle as player controls.
The existing remote and `/mujobots walk`/`stop` reject externally controlled
robots. `/mujobots getup` may request supported recovery while a control source
retains its claim; it does not transfer authority.
`releaseControl(reason)` clears authority before the source callback,
stops SHOOT, zeros WALK and removes external head targets. The source handles
its own driver/session/network lifecycle.

`beforeStep(context)` executes before native control submission. `controlsApplied`
is invoked only after semantic actions have fed native controls; this event is
distinct from receiving a network message. `afterTick(observation)` supplies the
final physical state for downstream status publication.

`requestRecovery()` and `context.recover()` use the same robot-owned physical
recovery path. A request is available after measured fall detection or a failed
get-up, never merely because a client asks. Recovery holds body ownership through
the actual supine/prone policy and stable upright verification; WALK/SHOOT
requests cannot override its torques. After success, WALK history is reset and a
zero-speed takeover smoothly adopts the live posture. Controller phase, targets,
inference count and pending recovery request survive NBT restoration. See
[recovery.md](recovery.md) for source provenance and current verification scope.

`RobotEntity.appearance()` and `referee()` return null when the controller does
not implement the feature; the entity does not advertise no-op marker interfaces.
`RobotController.handoff()` similarly returns an optional locomotion checkpoint
capability. `RobotDribble`'s reference selection/phase and optional plant
configuration describe reference/ball controllers; walking policies do not
inherit those concepts as mandatory SPI methods.
`RobotAppearance.appearance(rgb, number)` sets per-robot cosmetic metadata and persists
it to NBT. The renderer tints torso/armor with that entity's RGB and draws the
player number on its chest and back; zero hides the number. Shared mesh/material
objects are never modified, so multiple players can have different colors.

`RefereeResettable.refereeReset(feet, yaw)` queues an explicit match-setup placement at the
next native boundary, resetting root/joint velocities and the locomotion state.
It belongs to trusted referee/scenario logic and is not exposed through the
driver control context. Recovery never calls it. Robots without it keep their
physical position during referee setups.

`PhysicalRobot` extends MuJoCraft's `PhysicsParticipant` and is meant for trusted
integrations in the same JVM (MinePilot, MineArena). It may change between
releases. It reads state and renders; motion still goes through the control
source. Methods: `physicsSteps()`, `policySteps()`, `ballSkillPolicySteps()`,
`uprightCosine()`, `walkCommand()` (latest requested WALK), `stopMotion()` (zero
WALK and end any SHOOT/kick/dribble), `ballSkillActive()`, `standingHeight()`,
`renderSample(delta)`, `renderFrames()`, `bodyIndex(body)` (−1 if unknown),
`rootBody()`, `viewBody()`/`viewOffset()` (first-person eye) and `footBodies()`
(qualified native bodies used for foot–ball contact accounting).
`walkCommand()`, `stopMotion()` and `footBodies()` are server-only.
MujoBots registers every `PhysicsParticipant` entity of its own namespace with
the shared scene, and the football ball attributes touches and foot contacts to
any `PhysicalRobot`.

`PhysicsParticipant` callbacks receive MujoCraft's `PhysicsBackend` interface.
MuJoCo remains the sole real/default backend. Trusted integrations use named
body/joint/actuator/sensor queries and `jointLayout(names)` for generalized
coordinate dimensions and offsets, with capability checks for optional force,
contact, impulse and sensor features. Unsupported capabilities fail explicitly.
Backend snapshots are opaque and reject another backend or changed captured
model. See [the backend contract](../../MujoCraft/docs/backend.md).

Cross-mod native-step observers register with `PhysicsWorld.addStepListener`.
Each server-thread callback receives `(world, backend, stepIndex, simulationTime)`
after every participant has submitted controls and before the 2 ms integration.
The callback index/time remain continuous through scene rebuilds. MinePilot's
body stream uses this API without a cross-mod mixin. Recording and body-stream
translations both use absolute Z-up world coordinates, WXYZ, with
`MC = (x, z, -y)`; see [recording.md](recording.md). Backend callback positions
themselves remain relative to the shared scene anchor.

Coordinates use Minecraft world position (Y up), with robot-local forward +X and
left corresponding to world −Z at native yaw zero. Native yaw increases toward
world −Z. Head targets are clamped to the robot's physical joint limits; head servo
torques are produced inside MujoBots using the robot's existing gains and effort
envelope. Policy files and the original update rates remain in their
existing robot package.

The external source and its player identity are never serialized. A generic
`externalControlled` save marker clears only an externally held WALK/SHOOT
request on restoration (T2 and G1). Ordinary remote WALK commands retain their existing
persistence behavior. Generic passenger hooks permit only passengers admitted
by the active source; a passenger relationship alone is not control authority.
`getControllingPassenger()` remains null so vanilla client-authored vehicle
transforms cannot take over MuJoCo.

This is an in-process trusted-mod API. Contexts and callbacks are used on the
server thread for their current native step. It is not a remote actuator
protocol or a general robot/sensor standard. Physical contacts and simulation
remain the responsibility of MuJoCraft, while camera observations and more robot
packages remain future capability extensions.

## Champion kick adapter

MinePilot's `minepilot.champion` adapter uses the existing claim, WALK, semantic
SHOOT and recovery paths. Kick uses the installed BallSkill when the
robot advertises shooting; power 1–10 maps linearly to the installed shot-speed
range. Otherwise it approaches behind the ball and walks through within the
robot's envelope. No additional kick policy or direct ball actuation is included.
MineArena's builtin showcase AI uses the same capability rule and admits
walking-only robots; appearance and referee placement remain optional. See the
[Champion guide](../../MinePilot/docs/champion.md) for the complete contract.
