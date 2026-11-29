# Scripted capture verification

Run commands from `MujoBots/`. Use Java 21 and stop if free disk falls below
3 GB. These commands open Minecraft and are for Claude's GUI-capable hosts.
The code/build sandbox must not run them.

## Player keys and look (first-person driving)

`{"tick":60,"key":"key.forward","down":true}` presses a registered
KeyBinding by its translation key. It stays down until a matching `down:false`.
Use separate steps at the same tick for simultaneous keys; author order is
preserved. A new down edge also enters the binding's `wasPressed()` queue, so
mod bindings work as well as movement. Repeating `down:true` while held adds no
extra edge. Finish, exit, failure and world disconnect release scripted holds,
including toggle sprint/sneak, without changing the player's toggle options.
Unbound keyboard bindings are addressed directly; no physical key code is
required. Unknown translation keys fail with an error in the script receipt.

Mouse-bound bindings go through `Mouse.onMouseButton`, so installed targeting
and click hooks see the same event as a real mouse click. They follow the
current mouse mapping, including its normal physical-button conflicts. For a
click, schedule `down:true` and `down:false` on consecutive ticks. The older
`use:true` step invokes item use directly; it does not represent a ground click.

Player look runs outside cinematic camera paths and leaves the player's
position under normal movement/vehicle control:

```json
{"tick":145,"look":{"relative":true,"yaw":-45,"pitch":0,"duration":2}}
```

`duration` is seconds at 20 script ticks per second. Omit `relative` for an
absolute yaw/pitch target. An explicit keyframe track uses the same seconds:

```json
{"tick":145,"look":[
  {"t":0,"yaw":-90,"pitch":0},
  {"t":1,"yaw":-115,"pitch":5},
  {"t":2,"yaw":-135,"pitch":20}
]}
```

Times must increase. An omitted zero-time key starts at the current player
look; segments ease in/out and take the shortest yaw turn. Pitch is clamped to
[-90,90]. A new look track replaces the previous one. A `camera` or `path`
step cancels player look; starting `look` during an active camera path is an
error. The runner stays alive through the last look endpoint. Look travels
through vanilla Mouse input with sensitivity/inversion converted to raw
motion; its own easing replaces cinematic-mouse smoothing during each input
update. Installed controller mouse hooks receive those deltas and may constrain
the physical camera (for example, a robot's neck limits). Relative tracks are
useful while driving such a camera.

`dev.mujobots.api.client.ScriptedInput.active()` exposes whether a validated,
running script contains `key` or `look` steps. It covers the setup ticks before
the first input step, so a preceding drive command keeps control on an unfocused
window. It is false while waiting for the save, for camera-only scripts, and
after finish/failure/disconnect. MinePilot uses this client API for driving and
head-control focus; ordinary players still release control on focus loss. Other
screens still block driving; the live task screen remains allowed.

`scripts/checks/driving-check.json` is a complete dedicated-save example:
it spawns a nearby T2, runs `/minepilot drive` (nearest robot within six blocks),
holds forward+sprint for exactly 80 ticks / four seconds, turns while walking,
aims down and clicks a ground CHASE target with the MinePilot HUD visible.
Use a flat save with ground at Y=-60, the installed robot packs and MinePilot installed,
start in first person (F5), leave the window unfocused, and record the shot on the
GUI host. The existing `film` step records cinematic paths; it is not needed
for this first-person input script. Start the GUI-capable MinePilot launcher
with `-Dmujobots.clientScript=<absolute-path-to-driving-check.json>` and load
the dedicated **Driving Verification** save.

For a sibling development launcher, Claude can prepare MinePilot's client
classpath and use the existing script helper (these commands open Minecraft):

```sh
cd ../MinePilot
./gradlew prepareClientLaunch --no-daemon --max-workers=1
cd ../MujoBots
python3 scripts/launch-scripted-client.py \
  --launch ../MinePilot/.tools/client-launch.json \
  --script scripts/checks/driving-check.json \
  --directory .runtime/driving-unfocused --fresh --timeout 900
```

Use the host's Java 21 `JAVA_HOME` and the existing flat-world fixture; pass
`--fixture <flat-save>` if needed. For asta's production/shader launcher, deploy
both rebuilt MinePilot and MujoBots jars and supply this same driving script.

Claude's GUI-host check (including asta's locked GNOME session): leave the game
unfocused from before tick 30 through tick 220. Confirm MANUAL is acknowledged
after `/minepilot drive` and no "Input paused" appears. Measure the same T2's
horizontal root position at ticks 60 and 140: displacement must exceed **3 m**
during the 80-tick forward+sprint hold. The tick-145 look must turn the robot's
head/view while walking; tick 185 aims down. The paired `key.attack` steps at
205/206 must start a server-acknowledged **CHASE**, with its ground marker/HUD
visible in `screenshots/driving-chase.png` at tick 220. A passed script receipt
alone does not prove motion or CHASE. After exit/failure/disconnect, repeat an
ordinary manual drive and alt-tab: control must release as before. This check
requires the real GUI host; headless unit/GameTests do not establish it.

Current MinePilot uses **left-click ground for CHASE** (`key.attack`) and
right-click for the SHOOT overlay (`key.use`). A requested right-click CHASE
shot therefore uses left-click with the current controls; this script does not
change MinePilot's input contract. Other available generic steps include
`key.minepilot.takeover`, `key.minepilot.leave`, and
`key.minepilot.recover` (GET_UP), each with paired down/up edges.

`scripts/checks/capture-check.json` uses the dedicated **Exhibit Verification**
save, spawns `booster_k1` at `0.5 -60 0.5` with yaw `-90`, and hides the HUD.
It deliberately puts a tick-390 command before earlier camera steps to exercise
stable tick sorting. It captures front and side stationary paths, interrupts
the second path with a `/tp` camera, then films a two-second moving path at
10 fps with `/tick rate 10` (21 files, including both endpoints). Late render
frames may be duplicated; the receipt reports their count.

## Current-view recording

To capture the current player or robot driving view without a cinematic path,
provide a duration in seconds:

```json
{"tick":200,"film":{"name":"driver-view","fps":60,"duration":20}}
```

The camera stays under the normal player/robot controls. Timing uses world time,
as with cinematic films; the receipt reports duplicated late frames. Omitting
`duration` preserves the existing cinematic-path recording behavior. This writes
frame PNGs without audio, not a screen recording or proof of real-time frame rate.

## Game screens and evidence

An opt-in script can move the in-game menu pointer using window fractions, and
send a key directly to the currently open game screen. These steps never control
the operating-system desktop. A `pointer` step requires an open screen:

```json
{"tick":120,"pointer":{"x":0.5,"y":0.5}}
{"tick":121,"key":"key.attack","down":true}
{"tick":122,"key":"key.attack","down":false}
{"tick":140,"screenKey":"key.keyboard.e"}
```

A `frameProbe` step measures completed client frame intervals for the requested
number of script ticks. The receipt records the interval count, average FPS,
95th percentile and longest interval under `frameProbes`. Probes cannot
overlap. Keep screenshots and film capture outside a probe when comparing FPS,
and use the same resolution and frame limit for each run.

```json
{"tick":150,"frameProbe":{"label":"inventory-open","ticks":100}}
```

Set root-level `"observeEvery":5` to sample integrated-server robot and ball
state every five script ticks into the receipt. These are scene-truth samples,
not camera perception. `keyWhen` taps an existing binding after an observed
state has persisted for the requested world ticks, and records the trigger:

```json
{"tick":100,"keyWhen":{"robot":"t2","recovery":"FALLEN",
 "maximumUpright":0.25,"maximumSpeed":0.2,"delayTicks":20,
 "timeoutTicks":280,"key":"key.minepilot.recover"}}
```

Only one state key may be pending. It requires observations and fails on timeout;
it does not reset a pose, bypass recovery, or change a policy. When recording a
seated driver with a cinematic camera, the path changes the camera without
moving the passenger. Select a third-person perspective before an external
camera shot so first-person model-part culling does not hide the robot's head.

## macOS, no shaders

Use the task's JDK path, or its equivalent in the local workspace:

```sh
export JAVA_HOME=/path/to/jdk-21
./gradlew prepareClientLaunch --no-daemon --max-workers=1
python3 scripts/launch-scripted-client.py \
  --script scripts/checks/capture-check.json \
  --directory .runtime/capture-check-macos --fresh --timeout 900
```

This creates an isolated instance without shader mods. The default fixture is
`../MujoCraft/.runtime/client-verification/saves/MujoCraft Verification`;
use `--fixture <flat-save>` if that fixture is stored elsewhere. The launcher
keeps its prior arguments. Add `--keep-snapshot` only when retaining the copied
classes/resources for debugging; otherwise the snapshot is removed on exit.

## asta, pinned Iris and Complementary

Use the host's Java 21 `JAVA_HOME`. This route runs remapped production jars;
it does not load intermediary Iris/Sodium jars into a named Loom dev runtime.
First put the existing exact-version assets in `.runtime/pmc/downloads/`:

- `sodium-fabric-0.8.13+mc1.21.1.jar`
- `iris-fabric-1.8.14-beta.1+mc1.21.1.jar`
- `ComplementaryReimagined_r5.9.3.zip`

Use the existing portablemc environment at `.tools/launcher-venv/bin/portablemc`
(or pass its host path with `--portablemc`). These commands preserve the pinned
shader versions by supplying their files directly:

```sh
./gradlew build --no-daemon --max-workers=1
python3 - <<'PY'
from pathlib import Path
import shutil
source = Path('../MujoCraft/.runtime/client-verification/saves/MujoCraft Verification')
fixture = Path('.runtime/capture-fixture/Exhibit Verification')
if not fixture.exists():
    shutil.copytree(source, fixture, ignore=shutil.ignore_patterns(
        'session.lock', 'entities', 'playerdata', 'advancements', 'stats', 'mujocraft_physics.dat'))
instance = Path('.runtime/capture-check-iris')
(instance / 'shaderpacks').mkdir(parents=True, exist_ok=True)
(instance / 'config').mkdir(exist_ok=True)
shutil.copy2('.runtime/pmc/downloads/ComplementaryReimagined_r5.9.3.zip', instance / 'shaderpacks')
(instance / 'config/iris.properties').write_text(
    'enableShaders=true\nshaderPack=ComplementaryReimagined_r5.9.3.zip\n')
PY
python3 scripts/launch-production-client.py \
  --instance .runtime/capture-check-iris \
  --world-from '.runtime/capture-fixture/Exhibit Verification' \
  --jars ../MujoCraft/build/libs/mujocraft-0.3.1.jar \
    build/libs/mujobots-0.5.0.jar build/libs/mujobots-k1-0.5.0.jar \
    build/libs/mujobots-onnxruntime-1.31.1.jar \
    .runtime/pmc/downloads/sodium-fabric-0.8.13+mc1.21.1.jar \
    .runtime/pmc/downloads/iris-fabric-1.8.14-beta.1+mc1.21.1.jar \
  --script scripts/checks/capture-check.json --timeout 900
```

Do not add the production helper's `--modrinth` or `--shaderpack` options for
this pinned check: those options select versions dynamically. That helper
installs Fabric API and uses its existing shared game cache.

## Inspect each run

Set `CAPTURE_INSTANCE` to the instance just run, then execute:

```sh
CAPTURE_INSTANCE=.runtime/capture-check-macos python3 - <<'PY'
from pathlib import Path
import hashlib, json, os
root = Path(os.environ['CAPTURE_INSTANCE'])
receipt = json.loads((root / 'client-script-receipt.json').read_text())
assert receipt['status'] == 'passed' and receipt['errors'] == [], receipt
shots = [root / 'screenshots' / f'capture-{view}.png' for view in ('front', 'side', 'teleport')]
frames = sorted((root / 'film/capture-check').glob('*.png'))
assert len(receipt['screenshots']) == 3, receipt
assert [p.name for p in frames] == [f'{i:05d}.png' for i in range(21)], len(frames)
def digest(path):
    data = path.read_bytes()
    assert data.startswith(b'\x89PNG\r\n\x1a\n'), path
    return hashlib.sha256(data).hexdigest()
assert len({digest(p) for p in shots}) == 3, 'Camera views are identical'
unique = len({digest(p) for p in frames})
assert unique > 1, 'Film frames are identical'
assert not list(root.glob('class-snapshot-*')), 'Unexpected retained snapshot'
print({'screenshots': 3, 'film_frames': len(frames), 'unique_film_frames': unique,
       'films': receipt['films']})
PY
```

Repeat with `CAPTURE_INSTANCE=.runtime/capture-check-iris`. Visually inspect all
three screenshots and the first/middle/last film frames on both hosts: the K1
and ground must be visible, the camera views must match their front/side/back
positions, and no HUD should appear. On asta also confirm the log loads the
specified Iris/Sodium versions and the Iris shader UI/config selects
Complementary Reimagined r5.9.3. Hash checks alone do not establish scene content
or that a shader pack was active. For a preview, if ffmpeg is available:

```sh
ffmpeg -y -framerate 10 -i .runtime/capture-check-iris/film/capture-check/%05d.png \
  -c:v libx264 -crf 18 -pix_fmt yuv420p .runtime/capture-check-iris/capture-check.mp4
```

Repeat the macOS scripted-helper command once more and check that no
`class-snapshot-*` directories remain in that instance. Startup pruning preserves
snapshots referenced by live processes, active snapshot leases, and explicit
`.keep` markers. If process inspection is denied, old snapshots are retained
with a diagnostic; the current run still cleans its own snapshot on exit.
