# MinePilot player driving and Arena AR interaction

Started 2026-11-04. Historical status: **server and actual-client paths passed**.
The interface revision below has its own acceptance record; historical receipts
are not evidence for the revised controls.

## Interface Revision

### Continuous Goals and Precise Positioning (2026-11-18)

Left-click a ground point for position only. Left-drag locks the press location
and uses the ground direction for final heading, independent of wheel-adjusted
speed. The drag requires 12 logical pixels and 0.2 m of ground separation;
an invalid drag is cancelled, never silently converted into another intent.
Right-drag retains explicit ball identity and independent strength.

Drafts use hollow cyan rings, pending submissions use pale diamonds, and
server-accepted targets use amber centers and heading arrows. Rejected targets
briefly show an X while the old accepted task remains intact. These are target
connections, not predicted navigation routes.

Ordinary clicks and heading drags report `reached` when position error is
<= 0.25 m and, for heading goals, heading error is <= 0.12 rad. They do not wait
for zero velocity or a stability window. The ordinary approach profile retains
more terminal motion than the precise-position profile. A new goal can replace
an active goal or follow a reached one immediately, with no mandatory stop/rearm
transition. With no further goal, zero WALK requests let the real policy
decelerate naturally; `reached` never claims the body is already stationary.

Select "Settle at next target" in the command pointer to explicitly request
precise positioning. The draft and active HUD identify it.
Only this intent reports `completed` after position/heading tolerance, horizontal
speed <= 0.18 m/s and angular speed <= 0.20 rad/s continuously for 0.6 native
seconds. Leaving tolerance resets its timer. New goals and manual takeover can
still interrupt it before it settles. The checkbox resets on submission,
cancellation, view changes or pointer exit; it is not a persistent interaction mode.
It does not require an extra keyboard chord while the command binding is held.

Both outcomes enter WATCH, without enabling head-follow body turning. Mouse
observation continues there, through physical head joints or the declared
headless virtual view; body movement still requires a fresh direction or explicit
takeover. The body settling monitor remains separate from task readiness.
All motion uses semantic WALK and real policy dynamics, never root teleports or
freezes.

Five native seconds without 0.08 m of cumulative progress reports only lack of
approach, not an invented obstruction diagnosis. An unfinished ground-target task expires
after 60 native seconds with an unknown outcome and cleared high-level request.
An eight-second acknowledgement timeout also attempts WATCH, blocks further
spatial submissions and requires explicit takeover; it does not assert that
the stop request reached the server.

F8 offers an optional persistent toggle command pointer. Hold-to-command remains
the default. Toggle stays open on key release, closes on the next press, and
shows an ON badge. Stop, takeover, menus, focus loss and posture protection
unlatch it and discard drafts. Settings persist `toggleCommand` alongside the
existing HUD preferences.

The original `drive` and `drive_pose_v2` codecs are unchanged and retain their
legacy settling semantics. New goals use `drive_goal_v3`, with explicit
heading-presence and precision fields. `interactionVersion=3`,
`arrivalModesAvailable` and, when needed, `poseAvailable` are checked before
sending. Older servers are rejected instead of silently changing the goal's
meaning. Status uses `taskSequence`, `taskKind`, `taskState`, `taskPhase`,
`terminalSequence` and `terminalResult`, separate from action acknowledgements.
Rejected replacements preserve the accepted task identity; stale completion
cannot revive cancelled tasks or overwrite newer targets. `resultSequence` ties
the captured native arrival distance, heading, speed and time to the result;
`motionSettled` describes current body motion independently.

Fresh evidence and limitations are in [continuous-goal acceptance](evidence/interaction-flow/README.zh-CN.md).
The [first P1/P2 acceptance](evidence/interaction-p1p2/README.zh-CN.md) is a historical record
of the earlier always-settle behavior, not the current default.
SHOOT availability is pack-specific. Applied shooting without physical contact
evidence is displayed as unverified, never as a successful kick or goal.

### Explicit Command Pointer (P0, 2026-11-17)

Hold the remappable command binding (Left Alt by default) to open the live
pointer. Release it to discard any draft and return to observation. Only
mouse releases belonging to a gesture begun in the current pointer can submit
a task. A new direction-key press cancels an ordinary task and atomically
requests MANUAL with that movement input. Previously held movement must be
released before it can interrupt a newly submitted task.

Pointer state no longer follows CHASE/SHOOT state or the physical neck limit.
Opening it from MANUAL sends zero-motion WATCH; opening it during an automatic
task leaves that task running. Releasing the pointer without submitting does
not cancel the old task. Stop, leave, takeover, view changes and focus loss
discard drafts, and residual mouse releases cannot submit them.

Right drag requires an explicitly selected ball. Direction and strength are
independent; the wheel or +/- changes the active draft parameter. The HUD's
accepted shot uses the server's ball UUID and endpoint, not an unconfirmed
client arrow. Head limits are display status, not input-mode triggers.
Posture/recovery protection rejects ordinary driving and clears queued motion.
Returning from menus or focus loss requires explicit takeover even if direction
or command keys remain held. Command bindings that overlap core driving or
Minecraft or other installed mod actions show a conflict instead of opening the
pointer. Takeover checks all configured bindings too, including optional Iris
reload on R. Conflicts never justify stealing another action's binding.

See [the V2 interaction design](interaction-design-v2.zh-CN.md) for phase
boundaries. Final-heading control and stable physical completion are not part of
P0. Historical actual-client acceptance below does not verify this revision.

The [P0 acceptance record](evidence/interaction-p0/README.zh-CN.md) contains
41 unit tests, 69 server GameTests, and fresh 1080p Chinese / 4K English client
receipts and original screenshots. Client input is synthetic and bounded to
the dedicated verification save, not an OS-input or human-usability claim.

The gameplay HUD is now compact and bottom-centered by default. F8 opens native
interface settings with six anchor positions, world markers and diagnostics.
Preferences persist in `config/minepilot-hud.properties`; diagnostics default off.
F1 hides world target markers as well as the HUD. Hints are localized and follow
the robot's capabilities and the player's actual bindings.

R is the new default takeover key. Existing bindings are not rewritten. If an old
F binding conflicts with Swap Hands, swapping wins and a warning directs the
player to Key Binds. Only an aimed robot within six blocks can be acquired;
nearest-robot fallback is removed, including from `/minepilot drive`. Empty-hand
interaction is main-hand only, so an empty offhand cannot hijack item use.
X stops the current task without dismounting. Opening settings or losing focus
still releases motion; returning to the world never automatically resumes it.

Action acknowledgements carry `actionSequence`, `action`, and `actionResult`,
independent of subsequent input heartbeats. The client matches session and
sequence, distinguishes received/applied/rejected, and stops waiting after eight
seconds without inventing success or failure. Recovery rejection never claims
that autonomous recovery has started. Both client and server should be updated;
an older server cannot supply structured confirmations.

A2 (2026-11-10) adds agent drivers through the same control-source admission and
player takeover path. The local bridge, saved robot names, transient agent labels,
Python SDK and MCP tools are described in [bridge-protocol.md](bridge-protocol.md).
Current A2 server/SDK evidence and measured T2/G1 headless squares are separate in
[bridge-validation.md](bridge-validation.md); they do not extend the historical
actual-client screenshot acceptance below.
This separate mod depends on MujoBots for T2 WALK/SHOOT, robot capability/state
access and synchronized rendering. The local Arena repository is a read-only
behavioral reference.

## User task and controls

The player enters T2, looks and moves from the robot, points at a ground target
to request CHASE, and can interrupt back to manual control. The HUD separates
local requests, server-confirmed control and observed motion.

Any installed MujoBots `ControllableRobot` can be driven the same way; T2 and G1 are
selected by the same takeover key, right click and `/minepilot drive`. WALK is
clamped to the robot's `RobotCapabilities`. Unsupported skills are omitted from
actionable hints and explained if requested. G1 has no head joint (look yaw still steers the body and
turns the first-person view), offers shooting when its installed pack provides
that capability, and refuses GET_UP
because no recovery policy is installed.

The reference is Arena's current
`components/unity/Assets/MuJoCoFrontend/WorkbenchARControl.Input.cs`,
`WorkbenchARControl.Presentation.cs`, and `ArenaARSession.cs`, rather than older
Web controls.

| Input | Current MinePilot interaction contract |
|---|---|
| W/S, A/D | Robot-local forward/back and left/right translation |
| Normal / MC sprint / MC sneak | 1.5 / 3 / 0.5 m/s; sneak takes priority; normalized diagonals and lateral limit ±1 m/s |
| Mouse | MANUAL head moves first; CHASE mouse controls head only and never turns the body |
| Hold command binding (default Left Alt) | Open live command pointer; release discards draft, not the running task |
| Takeover binding (default R) | Acquire the aimed robot or interrupt into MANUAL; remappable |
| Stop binding (default X) | Stop the current task without leaving the robot |
| Interface settings (default F8) | Configure HUD anchor, world markers and diagnostics |
| MC perspective key (F5 by default) | Vanilla first person, third-person rear and third-person front views |
| Esc / focus loss | Release control and stop motion requests |
| Direction key during an ordinary task | Cancel task and apply MANUAL movement in the same request |
| Left click/release in command pointer | CHASE with target preview and active target |
| Left ground drag in command pointer | Position + heading; ordinary arrival does not require standing still |
| Settle at next target, checked in command pointer | One-shot precise positioning, including the physical stability window |
| Ordinary left/right click | No task submission or vanilla block attack/use while driving |
| Right drag from explicitly selected football | SHOOT; direction is independent of wheel-adjusted strength |
| GET_UP binding (default H) | Request robot-owned fall recovery; status is shown in HUD |
| + / − | Next CHASE ±0.15 m/s, range 0.15–3; SHOOT strength ±0.5, range 1–9 |

Mouse scale is 0.0025 rad/pixel; local head request yaw clamps to ±1.2 and pitch
to [-0.65,0.7] rad. Initial request pitch is 0.45 rad. The physical T2 head
envelope remains yaw ±1.13446 and pitch [-0.349066,0.436332] rad; the robot API
clamps requests and the camera follows actual delayed head pose. MC positive
mouse Y means look down. Body turn is zero within ±0.35 rad, then sign(yaw) ×
min(1.5,(abs(yaw)−0.35)×3). The head residual subtracts the body's observed change
in heading. Default next CHASE is 1.5 m/s and SHOOT
strength is 3. Strength is a controller request, not measured ball speed.

When CHASE reaches the physical neck yaw envelope, MinePilot keeps mouse capture
unchanged and reports the head limit. The accepted SHOOT arrow remains visible until
the server leaves SHOOT. The user's subsequent correction supersedes Arena's modifier and observation
bindings: movement, sprint and sneak follow Minecraft's configured bindings
(default Ctrl sprint, Shift sneak), with no separate V observation key. Sneak
requests precision movement while driving rather than passenger dismount.
Empty-main-hand right-click, the takeover binding while aiming at an available robot, or
`/minepilot drive` enters. The remappable leave binding (default G) or
`/minepilot leave` exits. F5 also works while the non-pausing task pointer is
open. Menus and focus loss release motion; takeover is required to resume.
An explicitly running MujoBots input script counts as focused input through
`dev.mujobots.api.client.ScriptedInput`, including its setup ticks before the
first key/look step. This also permits scripted head control on an unfocused
capture desktop. The task screen remains live; other screens still release
motion. Camera-only scripts do not bypass focus loss. The unfocused driving
check and its remaining GUI-host acceptance are documented in
[scripted-capture.md](../../MujoBots/docs/scripted-capture.md).
Custom actions belong to the MinePilot key-binding category. HUD hints must show
the active bound keys rather than hard-coded F/G labels.

## Geometry and authority

MC target selection uses actual game geometry and ball entities. It does not
provide Arena's RGB detector, localization or confidence estimates. The HUD
must identify MC scene state and must not fabricate detection boxes.

CHASE initially uses direct ground-target feedback through the existing learned
WALK controller on flat terrain. It does not establish navigation around walls,
stairs or general pathfinding. Fall recovery is a separate MujoBots capability,
using the original Arena get-up policies and no teleport/root assistance. The target indicator must distinguish
preview, submitted request, active target, arrival and rejection.

MuJoCo remains the only robot movement solver. Player controls produce WALK,
head or SHOOT requests, never client-authored robot root transforms. A transient
driver session owns control; stale input, dismount, disconnect and unload must
stop it. Normal remote WALK persistence must retain its existing behavior.

The camera, robot and ball must sample the same native display timeline.
First-person rendering hides the operator's human body/hands and T2 head shell,
while third person shows the robot. HUD command velocity and actual velocity
must remain separate.

## Acceptance

- [x] Enter, move/turn through production client/network/policy paths and exit.
- [x] Server rejects stale/non-driver input and a competing source; takeover cancels the automatic task.
- [x] Actual rendered-camera collision ray selects ground; CHASE approaches and enters its 0.25 m arrival radius; remapped H interrupts another CHASE.
- [x] Player SHOOT produces measured native foot/ball impulse and moving ball.
- [x] HUD, ground markers and first/back/front camera views captured in actual Minecraft.
- [x] Release and leave clear requests; server heartbeat expiry stops movement; separate-JVM reload clears active driver authority/held command.
- [x] 47 JVM/native tests, 9/9 combined GameTests and independent review pass.

The actual-client probe injects synthetic key intents through production
client payloads, server admission, semantic API and policy; it is not OS-level
keyboard/mouse automation. The dedicated fixture also presses the actual sneak
KeyBinding, tests default takeover then remaps it to H, and checks the live HUD
key label. Focus-loss behavior is implemented and reviewed; synthetic-focus
override is enabled only in the exact opt-in verification save, so it is not a
human interactive focus-loss acceptance claim.

Current receipts and original framebuffer PNGs live in
`docs/evidence/player-driving/`; older passing iterations are retained in
`historical/`. The launcher exits only on a fresh passed receipt of the selected
mode. It copies original framebuffer bytes and never captures other apps.
The verification saves while a driver command is active; the subsequent reload
uses a new JVM and requires the same robot UUID, no external source, zero WALK
request and continuing native steps.

```sh
JAVA_HOME=../MujoCraft/.tools/jdk/Contents/Home ./gradlew :build :test :mujobots:test :mujocraft:test :prepareClientLaunch :runGametest
python3 scripts/launch-driving.py --mode verify --fresh
python3 scripts/launch-driving.py --mode reload
```

CHASE is a straight-line flat-ground controller, without obstacle pathfinding.
Historical arrival below meant entering the 0.25 m radius and requesting
zero WALK; physical deceleration can continue afterward. Body speed requests
remain subject to the T2 policy's original backward/lateral limits. Original
soft-contact overlap and intermittent source-frame holds remain as documented
in MujoBots's rendering record.

## Final actual-client observation

The accepted robot UUID is `b4580567-79a4-4b56-b404-6f08fd72148b`.
The synthetic ordinary-forward segment produced **2.52183 m** of physical
displacement. Captured server requests were 1.5 / 3 / 0.5 m/s for normal,
sprint and sneak. The actual velocity samples differ, as expected for policy
dynamics; the HUD displays both. Head-guided native body yaw changed
**0.206981 rad** in the tested segment.

The rendered-camera ray selected a real ground point; CHASE entered its
0.25 m arrival radius, and a second CHASE was interrupted through the remapped
H binding. Release and explicit exit zeroed the request. The player SHOOT
path produced **1.936826 N·s** additional native foot/ball impulse and a sampled
ball speed of **4.28936 m/s** before the harness interrupted at its first
qualifying contact. This proves the player action reaches physical SHOOT; it
is not a full-shot maximum-speed/range or goal claim.

The verification then saved with an active driver WALK request at **11,925**
native robot steps. A separate process reopened the same robot at **14,100**
steps, with no external authority and zero held request. `drive-client-reload`
has its own phase-specific fields; its false values for earlier unexecuted
verify-only stages are not failures. `verification.json` consolidates the phases.

Actual PNGs were inspected for first person, CHASE preview/active targets,
third-person rear/front and SHOOT. The final front image was captured after
the perspective had rendered for multiple ticks. Raw frames retain their
original framebuffer bytes. These checks do not establish broad multiplayer
capacity, real-human usability scores or behavior on arbitrary terrain.
