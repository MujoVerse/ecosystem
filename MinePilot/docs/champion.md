# Run your Booster Champion 3v3 code in Minecraft

MinePilot runs a `soccer_sim`-style `SoccerSimAgent` through its existing local
robot bridge. MineArena supplies the field, referee and opponents. The strategy
directory, including `agent.toml`, `src/main.py`, `Player` and framework sources,
can remain unchanged. This is an independent compatibility adapter, with no
official Booster support or affiliation.

Install the matching MujoCraft, MujoBots, MinePilot and MineArena mods for
Minecraft Java 1.21.1, plus the ONNX Runtime library mod and K1 walking pack.
Optional T2/G1 walking packs add those robots to the showcase. Run Python on the
Minecraft server host: the authenticated bridge binds only to `127.0.0.1`.

From a source checkout, install the Python package:

```sh
cd MinePilot/python
python3 -m venv .venv
.venv/bin/python -m pip install -e .
.venv/bin/python -m minepilot champion example --output ./champion-example
```

`champion example` copies the pinned MIT example from the checkout, or fetches
the exact upstream archive when installed as a Python package. It verifies all
file hashes, retains the MIT licence and provenance, and refuses to overwrite
modified strategy files. The pin is
`BoosterRobotics/sim-3v3-simple-framework@b67be8dfa93d2ff0bffbbc8a438369fee63c63c2`.
Its copyright is `(c) 2026 李奇`. The interface reference is
`BoosterRobotics/booster_champion_example@178fd9c52bbcc039991a36708446a8be94aca483`,
`docs/developer_protocol.md` (Apache-2.0).

As an operator, stage a match in an empty area and enable the bridge:

```text
/minearena showcase champion
/minepilot bridge start
```

The command places a 14 × 9 m field, goals, three-row vanilla stands and a
scoreboard/clock at your position. An explicit position is also accepted:
`/minearena showcase champion 100 64 100`. A1/A2/A3 are K1 champion-agent seats.
B1 is builtin T2, B2 is builtin G1, and B3 is a K1 reserved for a player. Missing
T2/G1 packs fall back to K1 before any world edits.

Start the example, selecting the three A-team K1s in player order:

```sh
export MINEPILOT_BRIDGE=/absolute/path/to/gameDir/minepilot/bridge.json
.venv/bin/python -m minepilot champion run --team 0 \
  --robots booster_k1,booster_k1,booster_k1 ./champion-example
```

Use comma-separated UUIDs or bridge names for precise selection. Repeated type
IDs select that team's available numbered seats in ascending order. The launcher
rejects opponent robots and ambiguous names/prefixes. `--team 0` is protocol
team 1; `--team 1` is protocol team 2. `--bridge-file` overrides the environment
variable. If several dimensions have matches, select one with `--dimension`.

A player then approaches **B #3** and right-clicks it with an empty hand, or uses
`/minepilot drive`. Once the three A agents and B3 player are present, MineArena
advances through READY (3 simulation seconds), SET (1 second), and PLAY. The
official delayed robot-facing whistle still applies. Goal restarts and ball-out
restarts use the existing native GameController. Each accepted ball-out restart
waits two simulation seconds before automatic resume. Halftime remains a referee
action. `/minearena match clear` removes the match entities and its displays;
the vanilla field blocks remain.

Each seat can be assigned a controller intent:

```text
/minearena match slot away 3 builtin
/minearena match slot away 1 champion
/minearena match slot away 2 champion
/minearena match slot away 3 champion
```

The first command makes B3 an AI substitute for a human. The last three prepare
Team B for a second strategy process; run the same Python command with `--team 1`.
Changing intent releases an existing builtin controller; an active player or
agent retains its claim until it releases it. A player can take over an agent
mid-match under MinePilot's normal six-block admission rules. That agent handle
then stops issuing commands and does not automatically reclaim the robot. Exit
driving and rerun the launcher to return that seat to an agent. Reserved external
seats never silently acquire builtin AI. Ctrl-C stops and releases the launched
agent's claims.

The backend contract is:

| Interface | Minecraft behavior |
| --- | --- |
| `set_velocity(vx, vy, vyaw)` | Body-frame forward/left m/s and yaw rad/s, clamped to the installed walking envelope. Requires semantic `walk` mode. Ignored while kick owns the channel. |
| `kick(direction, power, ball_x, ball_y)` | Body-frame direction and ball position; installed BallSkill when advertised; power 1…10 maps linearly to minimumShotSpeed…maximumShotSpeed. Otherwise a continuing walking push within WALK limits. |
| `release_kick()` | Aborts the skill or push and sends zero WALK. |
| `request_mode(mode)` | `walk` enables semantic walking; other mode names stop it. Hardware gait/mode services are not emulated. |
| `get_up()` | Existing bridge recovery, rate limited to once per second. Availability and success belong to the installed robot controller. |
| `mode`, `fall_down_state`, `fall_down_recoverable` | Read-only state; fall and recovery capability come from observations. |

**Kick uses the robot's installed ball skill when it advertises shooting.**
The Champion adapter dispatches semantic SHOOT through the authenticated bridge,
converting team-frame heading to world heading. Shipped K1 (`booster_k1`) and T1
(`booster_t1`) packs include B-Human walking and in-walk kicks. T2 advertises a
kick when its matching ball-skill provider is installed. Shipped G1 and Go1 packs
do not advertise shooting. Otherwise the adapter approaches behind the ball, aligns
to the requested heading, and walks through it. Builtin AI follows the same
capability rule; ball motion comes from physical contact.

K1/T1 do not supply a get-up policy. In showcases the referee picks up a player
whose upright cosine stays below 0.5 for 5 simulation seconds. Recovery-capable
robots receive a get-up request first and a fixed 15-second recovery allowance;
a FAILED recovery uses the 5-second threshold. The referee issues the official
v19 PICKED_UP penalty, displays it on the boss bar, and uses the existing penalty
placement at the sideline. It starts the official penalty timer and unpenalizes
only after that timer expires. The same placement path restores an upright
player for re-entry. These are visible GC actions, saved in its journal, rather
than controller-driven resets during play. Ordinary matches keep manual referee
handling. Receipts include cumulative fallen simulation seconds and pick-ups
for each player.

Context uses the **team field frame**: centre `(0,0)`, own goal negative X,
opponent goal positive X, metres and radians. Minecraft X becomes planar X and
Minecraft -Z becomes planar Y. The adapter rotates both axes and heading for the
opposite defended side, including halftime; strategy code should not mirror
again. The caller's robot order defines handle IDs starting at 1. Teammate poses,
own-team penalty entries and goalkeeper numbering use the same order; unselected
human-driven teammates remain visible after those handles.

The strategy loop runs at 30 Hz, writing nonblocking intents. The bridge applies
commands on Minecraft's server thread; the observed acknowledgement rate/latency
can be slower than 30 Hz. Native robot observation subscriptions request 50 Hz;
the synchronized match view arrives at server-tick cadence. After 1.5 seconds without any snapshot, ball and all poses expire together;
players without poses are dropped before upstream strategy dispatch. During an
active feed, native ball observations expire after 1.5 seconds and poses after 2 seconds. More than 2 seconds without a
new referee revision stops motion and cancels kicks, independently of the
bridge's 500 ms WALK expiry. SET, stop, timeout and penalties also gate all sources
at MujoBots's final execution boundary.

`Client.match_snapshot()` / `AsyncClient.match_snapshot()` expose the read-only
robot-facing referee JSON, field centre/dimensions, ball, roster and observations.
The JSON uses protocol v19 names and preserves native delay. The native v20-only
penalties MOTION_IN_STOP and CAUTIONED map to the restrictive v19 categories
MOTION_IN_SET and PICKED_UP; `sourceVersion` and `sourcePenalty` retain their
original codes. No monitor/referee action endpoint is exposed to strategies.

Differences from Booster's simulator include Minecraft terrain and block
collision shapes, robot-specific locomotion and recovery, walking pushes,
server-tick transport, and optional referee-placement/appearance support. The
adult logical field dimensions match the pinned framework; vanilla paint is
coarse. Iron-bar posts leave an approximately 2.875 m collision opening, while
the scorer uses the nominal 2.6 m width. Robots without appearance support use
team/number name tags. Robots without referee placement keep their physical
position during setups and penalties. Debug drawing through ROS is not enabled.
No proprietary SDK or container is needed; the base-class stand-ins are injected
only while the launcher constructs the agent.

The pinned strategy source stays byte-identical. A stalled feed drops poses with
the ball before the original runtime dispatches players, avoiding its
`support(None)` assumption during the 1.5–2 second transport gap. Nominal 30 Hz
is a scheduling target; host load affects achieved rates.

For reproducible headless verification, compile an ordinary server launch and
run the two fixtures serially from `MinePilot/`:

```sh
./gradlew prepareChampionLaunch --no-daemon --max-workers=1
python/.venv/bin/python scripts/champion-match.py --opponent builtin --roster mixed \
  --scratch ./champion-results/work-mixed --output ./champion-results/mixed
python/.venv/bin/python scripts/champion-match.py --opponent builtin --roster k1 \
  --scratch ./champion-results/work-k1 --output ./champion-results/k1
```

The mixed roster is Team A = T1/K1/T1, Team B = K1/T2/G1. The `t1-k1`
roster is Team A = T1/K1/T1, Team B = K1/T1/K1; `k1` uses six K1s. Each uses
the unchanged example and actual bridge, with builtin AI on Team B. Use
`--roster t1-k1` for the shipped K1/T1 combination. `--opponent champion` runs
an example process for Team B instead.

The configured official half is 600 seconds. Receipts distinguish an actual
FINISHED/zero-clock half from the zero-strategy/command-error quality gate; early
or mercy finish is not called a full half. They include goals, per-robot native
foot-contact episodes (>1 N), falls (20 Hz upright cosine <0.5 transitions),
per-player fallen seconds and referee pick-ups,
server tick timing, native skill inference counts, observation sequence/queue
drops and strategy errors. A per-second simulation trace preserves ball positions
and referee notices. Zero goals or fallen robots are valid observations.
The runner removes its own server scratch after preserving receipts and logs.
Check free disk before each build and run; the runner stops below 3 GB.

F10 adds `--profile` to retain a bounded128 MB JFR next to the match receipt.
It enables optional native/contact/inference/observation timing and reports
native errors, retry recoveries, rebuild recoveries and convex collision
fallbacks. `native_step`, `control_callbacks` and `entity_sync` are separate
physics phases; contact/inference/observation timers are nested inside them and
must not be added again. Startup before fixture readiness is outside the timed
half; its overload warnings remain in the retained server log. The runner also
captures the first native failing model/integration state locally when disk
permits. Those files may contain private installed geometry and are not release
inputs. See the current workspace `output/F10-report.md` for measured gates.

