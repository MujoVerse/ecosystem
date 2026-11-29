from copy import deepcopy
import hashlib
import json
import math
from pathlib import Path
import sys

import pytest

from minepilot.champion import MinePilotBackend, MinePilotContextSource
from minepilot.champion.cli import install_example
from minepilot.champion.launcher import load_agent, resolve_robots


CAP = dict(minimumForward=-.3, maximumForward=1.6, maximumLateral=.3, maximumYawRate=1.8)
FIELD = dict(length=14., width=9., penalty_dist=2.1, goal_width=2.6, circle_radius=1.5,
             penalty_area_length=3., penalty_area_width=6., goal_area_length=1., goal_area_width=4.)


class Bridge:
    def __init__(self):
        self.walks, self.recoveries, self.shots = [], [], []

    def walk(self, robot, vx=0, vy=0, yaw=0):
        self.walks.append((robot, vx, vy, yaw))

    def recover(self, robot):
        self.recoveries.append(robot)

    def match_snapshot(self):
        return frame()

    def shoot(self, robot, ball, heading, speed):
        self.shots.append((robot, ball, heading, speed))


def frame():
    game = dict(version=19, packetNumber=4, playersPerTeam=3, competitionType="MIDDLE",
                stopped=False, gamePhase="NORMAL", state="PLAYING", setPlay="NONE", firstHalf=True,
                kickingTeam=255, secsRemaining=540, secondaryTime=0,
                teams=[dict(teamNumber=team, fieldPlayerColour=team-1, goalkeeperColour=team-1,
                            goalkeeper=3, score=team-1, penaltyShot=0, singleShots=0, messageBudget=0,
                            players=[dict(penalty="NONE", secsTillUnpenalised=0, warnings=0, cautions=0)
                                     for _ in range(20)]) for team in (1, 2)])
    return dict(match_id="match", ball_id="ball", referee_sequence=7, native_step=100, center=[100., 64., 200.], field=FIELD,
                game=game, ball=[103., 64.1, 197.],
                players=[dict(uuid=f"r{i}", team=1 if i<4 else 2, number=(i-1)%3+1, type="booster_k1",
                              slot="champion", controlled_by="agent", ball_touches=0, falls=0,
                              observation=dict(root_position=[100.+i, 64., 201.], yaw=.2, upright=1., native_step=100,
                                               recovery=dict(state="READY", available=False, ownsBody=False)))
                         for i in range(1, 7)])


def source(team=0, robots=("r1", "r2", "r3")):
    clock = [100.]
    result = MinePilotContextSource(team=team, robots=robots, clock=lambda: clock[0])
    result.update(frame())
    return result, clock


def test_context_coordinates_timestamps_field_and_protocol_mapping():
    src, clock = source()
    context = src.context(clock[0], 1/30)
    assert (context.now, context.dt, context.team_id) == (100., 1/30, 1)
    assert (context.ball.x, context.ball.y, context.ball.last_seen_at, context.ball.confidence) == (3., 3., 100., 1.)
    assert (context.teammates[1].pose.x, context.teammates[1].pose.y) == (1., -1.)
    assert context.teammates[1].pose.theta == pytest.approx(.2)
    assert len(context.opponents) == 3
    assert context.field.goal_area_width == 4
    assert context.game.state.value == "PLAYING"
    assert context.game.get_team_state(2).score == 1
    changed = frame()
    changed["referee_sequence"] += 1
    changed["game"].update(state="PLAYING", setPlay="GOAL_KICK", stopped=True, kickingTeam=2)
    changed["game"]["teams"][0]["players"][1].update(penalty="INCAPABLE_ROBOT", secsTillUnpenalised=23, warnings=2, cautions=1)
    src.update(changed)
    game = src.get_snapshot().game
    assert game.set_play.value == "GOAL_KICK" and game.kicking_team == 2 and game.stopped
    player = game.get_player_state(1, 2)
    assert (player.penalty.value, player.secs_till_unpenalised, player.warnings, player.cautions) == ("INCAPABLE_ROBOT", 23, 2, 1)


def test_team_frame_mirrors_both_axes_and_heading_and_switches_at_halftime():
    src, clock = source(1, ("r4", "r5", "r6"))
    snap = src.get_snapshot()
    assert (snap.ball.x, snap.ball.y) == (-3., -3.)
    assert (snap.teammates[1].pose.x, snap.teammates[1].pose.y) == (-4., 1.)
    assert snap.teammates[1].pose.theta == pytest.approx(.2-math.pi)
    half = frame()
    half["game"]["teams"].reverse()
    half["game"]["firstHalf"] = False
    half["referee_sequence"] += 1
    src.update(half)
    snap = src.get_snapshot()
    assert (snap.ball.x, snap.ball.y) == (3., 3.)
    assert snap.teammates[1].pose.theta == pytest.approx(.2)


def test_pose_and_ball_age_are_native_observations_not_poll_time():
    src, clock = source()
    clock[0] += 1.6
    src.update(frame())
    assert src.get_snapshot().ball is None
    assert src.get_snapshot().teammates[1].pose is None
    clock[0] += .5
    src.update(frame())
    assert src.get_snapshot().teammates[1].pose is None
    assert src.get_snapshot().game is None
    updated = frame()
    updated["native_step"] += 1
    updated["referee_sequence"] += 1
    for player in updated["players"]:
        player["observation"]["native_step"] += 1
    src.update(updated)
    assert src.get_snapshot().ball is not None
    assert src.get_snapshot().game is not None


@pytest.mark.parametrize("gap", [1.5, 1.6, 1.999])
def test_stalled_fake_bridge_expires_feed_before_unchanged_support_dispatch(gap):
    bridge = Bridge()
    clock = [100.]
    root = Path(__file__).resolve().parents[2] / "examples" / "champion"
    loaded = load_agent(root, team=0, robots=["r1", "r2", "r3"],
                        capabilities={r: CAP for r in ("r1", "r2", "r3")},
                        sink=bridge, frame=bridge.match_snapshot(), clock=lambda: clock[0])
    try:
        runtime = loaded.agent.runtime
        loaded.agent.init_store(runtime._store)
        runtime._tick(clock[0])
        clock[0] += gap  # No new snapshot, while the two-second referee is still valid.
        snap = loaded.source.get_snapshot()
        assert snap.game is not None and snap.ball is None
        assert all(player.pose is None for player in [*snap.teammates.values(), *snap.opponents.values()])
        runtime._tick(clock[0])
        assert runtime.tick_errors == 0 and runtime.strategy_ticks == 2
        renewed = bridge.match_snapshot()
        renewed["native_step"] += 1
        for player in renewed["players"]:
            player["observation"]["native_step"] += 1
        loaded.source.update(renewed)
        assert loaded.source.get_snapshot().teammates[1].pose is not None
    finally:
        loaded.close()


@pytest.mark.parametrize("missing_ball", [True, False])
def test_fresh_poll_with_missing_or_expired_native_ball_skips_support(missing_ball):
    clock = [100.]
    bridge = Bridge()
    root = Path(__file__).resolve().parents[2] / "examples" / "champion"
    loaded = load_agent(root, team=0, robots=["r1", "r2", "r3"],
                        capabilities={r: CAP for r in ("r1", "r2", "r3")},
                        sink=bridge, frame=frame(), clock=lambda: clock[0])
    try:
        runtime = loaded.agent.runtime
        loaded.agent.init_store(runtime._store)
        runtime._tick(clock[0])
        clock[0] += 1.6
        fresh = frame()
        fresh["referee_sequence"] += 1
        if missing_ball:
            fresh.pop("ball")
            fresh["native_step"] += 1
            for player in fresh["players"]:
                player["observation"]["native_step"] += 1
        loaded.source.update(fresh)
        snap = loaded.source.get_snapshot()
        assert snap.game is not None and snap.ball is None
        assert all(p.pose is None for p in [*snap.teammates.values(), *snap.opponents.values()])
        runtime._tick(clock[0])
        assert runtime.tick_errors == 0 and runtime.strategy_ticks == 2
    finally:
        loaded.close()


def test_backend_mode_envelope_kick_exclusivity_and_abort():
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP)
    backend.set_velocity(1, 1, 1)
    assert bridge.walks[-1][1:] == (0, 0, 0)
    backend.kick(0, 5, .42, 0)
    assert backend._kick is None
    backend.request_mode("walk")
    backend.set_velocity(9, -9, 9)
    assert bridge.walks[-1][1:] == (1.6, -.3, 1.8)
    backend.kick(0, 5, .42, 0)
    assert bridge.walks[-1][1] == pytest.approx(.8)
    count = len(bridge.walks)
    backend.set_velocity(-.3, 0, -1)
    assert len(bridge.walks) == count
    backend.release_kick()
    assert bridge.walks[-1][1:] == (0, 0, 0)
    backend.set_velocity(.2, 0, 0)
    assert bridge.walks[-1][1] == .2
    backend.request_mode("prepare")
    assert backend.mode == "prepare" and bridge.walks[-1][1:] == (0, 0, 0)


def test_kick_walks_behind_ball_before_pushing_and_scales_power():
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP)
    backend.request_mode("walk")
    backend.kick(math.pi/2, 10, 1, 1)
    assert not backend._pushing
    assert abs(bridge.walks[-1][3]) <= CAP["maximumYawRate"]
    backend.release_kick()
    backend.kick(0, 2, .42, 0)
    low = bridge.walks[-1][1]
    backend.kick(0, 10, .42, 0)
    assert bridge.walks[-1][1] > low
    assert bridge.walks[-1][1] <= CAP["maximumForward"]


@pytest.mark.parametrize("heading_error,offset", [(1.474, .086), (-1.819, .088), (math.pi, 0.), (-math.pi, 0.)])
def test_walking_kick_aligns_at_staging_point_then_enters_push(heading_error, offset):
    src, clock = source(robots=("r1",))
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP, source=src)
    backend.request_mode("walk")
    f = frame()
    obs = f["players"][0]["observation"]
    obs.update(root_position=list(f["center"]), yaw=-heading_error)
    # Within the existing staging tolerance, with the residual staging point
    # straight ahead of the body. Position-only steering commands no rotation.
    f["ball"] = [f["center"][0] + .42 + offset * math.cos(heading_error),
                 f["center"][1] + .1, f["center"][2] + offset * math.sin(heading_error)]
    src.update(f)
    backend.kick(heading_error, 5, 0, 0)
    _, vx, vy, yaw = bridge.walks[-1]
    assert (vx, vy) == (0, 0)
    assert yaw == pytest.approx(max(-CAP["maximumYawRate"], min(CAP["maximumYawRate"], heading_error * 1.6)))
    assert not backend._pushing
    # Kinematic heading feedback only: this proves the command transition,
    # without claiming physical locomotion or a real ball contact.
    for _ in range(200):
        obs["yaw"] += bridge.walks[-1][3] * .02
        clock[0] += .02
        f["native_step"] += 10
        obs["native_step"] = f["native_step"]
        f["referee_sequence"] += 1
        src.update(f)
        backend.tick()
        if backend._pushing:
            break
    assert backend._pushing and bridge.walks[-1][1] > 0
    backend.release_kick()
    assert bridge.walks[-1][1:] == (0, 0, 0)


@pytest.mark.parametrize("team,robot", [(0, "r1"), (1, "r4")])
@pytest.mark.parametrize("power,speed", [(-2, 2), (1, 2), (5.5, 5), (10, 8), (20, 8)])
def test_installed_skill_maps_team_direction_and_power_and_stops_on_release(team, robot, power, speed):
    src, clock = source(team, (robot,))
    bridge = Bridge()
    backend = MinePilotBackend(bridge, robot, dict(CAP, shooting=True, minimumShotSpeed=2, maximumShotSpeed=8), source=src)
    backend.request_mode("walk")
    own = src.get_snapshot().teammates[1].pose
    backend.kick(.7, power, .42, 0)
    expected = math.atan2(math.sin(.7 + own.theta + team * math.pi), math.cos(.7 + own.theta + team * math.pi))
    assert bridge.shots[-1] == (robot, "ball", pytest.approx(expected), speed)
    count = len(bridge.walks)
    backend.set_velocity(1, 0, 0)
    assert len(bridge.walks) == count
    backend.release_kick()
    assert bridge.walks[-1][1:] == (0, 0, 0)
    backend.kick(.7, power, .42, 0)
    clock[0] += 2.1
    backend.tick()
    assert backend._kick is None and bridge.walks[-1][1:] == (0, 0, 0)


def test_referee_timeout_stops_even_an_agent_that_keeps_commanding():
    src, clock = source()
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP, source=src, clock=lambda: clock[0])
    backend.request_mode("walk")
    backend.set_velocity(.5, 0, 0)
    assert bridge.walks[-1][1] == .5
    clock[0] += 2
    assert src.referee_fresh
    clock[0] += .0001
    # Re-polling an old referee sequence cannot renew its lease.
    src.update(frame())
    backend.set_velocity(.5, 0, 0)
    assert bridge.walks[-1][1:] == (0, 0, 0)
    assert src.get_snapshot().game is None
    backend._kick = (0, 5, .42, 0)
    backend.tick()
    assert backend._kick is None and bridge.walks[-1][1:] == (0, 0, 0)


@pytest.mark.parametrize("change", [dict(state="SET"), dict(state="INITIAL"), dict(state="FINISHED"), dict(stopped=True), dict(gamePhase="TIMEOUT")])
def test_all_forbidden_referee_states_gate_backend(change):
    src, clock = source()
    f = frame()
    f["referee_sequence"] += 1
    f["game"].update(change)
    src.update(f)
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP, source=src)
    backend.request_mode("walk")
    backend.set_velocity(1, 0, 0)
    backend.kick(0, 10, .42, 0)
    assert all(call[1:] == (0, 0, 0) for call in bridge.walks)


def test_ready_allows_walking_but_no_ball_task_and_penalty_stops_walking():
    src, clock = source()
    f = frame()
    f["referee_sequence"] += 1
    f["game"]["state"] = "READY"
    src.update(f)
    assert src.allowed("r1") and not src.allowed("r1", ball=True)
    f = deepcopy(f)
    f["referee_sequence"] += 1
    f["game"]["teams"][0]["players"][0]["penalty"] = "PICKED_UP"
    src.update(f)
    assert not src.allowed("r1")


def test_get_up_rate_limit_read_only_fall_state_and_actual_recovery_capability():
    src, clock = source()
    bridge = Bridge()
    backend = MinePilotBackend(bridge, "r1", CAP, source=src, clock=lambda: clock[0])
    backend.get_up()
    clock[0] += .9
    backend.get_up()
    assert len(bridge.recoveries) == 1
    clock[0] += .1
    backend.get_up()
    assert len(bridge.recoveries) == 2
    f = frame()
    f["players"][0]["observation"].update(upright=.1, recovery=dict(state="FALLEN", available=False, ownsBody=False))
    src.update(f)
    assert backend.fall_down_state == "fallen" and not backend.fall_down_recoverable
    backend.request_mode("walk")
    assert backend.mode == "prepare"
    with pytest.raises(AttributeError):
        backend.mode = "walk"
    backend.close()
    count = len(bridge.walks)
    backend.set_velocity(1, 0, 0)
    assert len(bridge.walks) == count


def test_pinned_unmodified_agent_import_tick_and_isolated_runtime_shim():
    root = Path(__file__).resolve().parents[2] / "examples" / "champion"
    manifest = json.loads((root / "PROVENANCE.json").read_text(encoding="utf-8"))
    for name, digest in manifest["files"].items():
        assert hashlib.sha256((root / name).read_bytes()).hexdigest() == digest
    before = set(sys.modules)
    bridge = Bridge()
    loaded = load_agent(root, team=0, robots=["r1", "r2", "r3"], capabilities={r: CAP for r in ("r1", "r2", "r3")}, sink=bridge, frame=frame())
    try:
        runtime = loaded.agent.runtime
        assert runtime._config.control_hz == 30
        loaded.agent.init_store(runtime._store)
        runtime._tick(100.)
        runtime._tick(100. + 1/30)
        assert runtime._store.cur_phase.value == "normal"
        assert len(bridge.walks) > 0
        assert runtime.strategy_ticks == 2 and runtime.tick_errors == 0
        assert not any(name == "boosteros" or name.startswith("boosteros.") for name in set(sys.modules)-before)
        assert "booster_agent_framework" not in set(sys.modules)-before
    finally:
        loaded.close()
    assert not any(name.startswith(loaded.namespace) for name in sys.modules)


def test_example_install_preserves_bytes_licence_and_does_not_overwrite_strategy(tmp_path):
    root = install_example(tmp_path / "example")
    assert "MIT License" in (root / "LICENSE").read_text(encoding="utf-8")
    install_example(root)
    (root / "src/main.py").write_text("# my strategy\n")
    with pytest.raises(ValueError, match="modified file"):
        install_example(root)
    assert (root / "src/main.py").read_text() == "# my strategy\n"


def test_example_manifest_reads_and_writes_explicit_utf8(tmp_path, monkeypatch):
    read_text, write_text = Path.read_text, Path.write_text

    def read(path, *args, **kwargs):
        if path.name == "example.json":
            assert kwargs.get("encoding") == "utf-8"
        return read_text(path, *args, **kwargs)

    def write(path, *args, **kwargs):
        if path.name == "PROVENANCE.json":
            assert kwargs.get("encoding") == "utf-8"
        return write_text(path, *args, **kwargs)

    monkeypatch.setattr(Path, "read_text", read)
    monkeypatch.setattr(Path, "write_text", write)
    root = install_example(tmp_path / "example")
    assert json.loads((root / "PROVENANCE.json").read_text(encoding="utf-8"))["commit"]


def test_robot_resolution_respects_team_and_numbered_slots():
    catalog = [dict(uuid=f"r{i}", name="", type="booster_k1", loaded=True) for i in reversed(range(1, 7))]
    assert resolve_robots(["booster_k1"]*3, catalog, frame(), 0) == ["r1", "r2", "r3"]
    with pytest.raises(ValueError):
        resolve_robots(["r4"], catalog, frame(), 0)


def test_caller_player_order_remaps_referee_penalties_and_keeper_together():
    src, _ = source(robots=("r3", "r1", "r2"))
    f = frame()
    f["referee_sequence"] += 1
    f["game"]["teams"][0]["players"][2]["penalty"] = "INCAPABLE_ROBOT"
    src.update(f)
    snap = src.get_snapshot()
    assert snap.teammates[1].pose.x == 3.
    assert snap.game.get_player_state(1, 1).penalty.value == "INCAPABLE_ROBOT"
    assert snap.game.get_player_state(1, 2).penalty.value == "NONE"
    assert snap.game.get_team_state(1).goalkeeper == 1
    assert not src.allowed("r3") and src.allowed("r1")


def test_partial_team_agent_can_observe_player_driven_teammate():
    src, _ = source(robots=("r2",))
    snap = src.get_snapshot()
    assert len(snap.teammates) == 3
    assert [snap.teammates[i].pose.x for i in (1, 2, 3)] == [2., 1., 3.]
    assert snap.game.get_team_state(1).goalkeeper == 3


@pytest.mark.asyncio
@pytest.mark.parametrize("websocket_close", [False, True])
async def test_disconnect_cleanup_preserves_metrics_without_masking_failure(monkeypatch, tmp_path, websocket_close):
    import asyncio
    from websockets.exceptions import ConnectionClosedError
    from minepilot.champion import launcher

    class Disconnected:
        queue_drops = sequence_gaps = observations_received = 0

        async def __aenter__(self):
            self.polls = 0
            return self

        async def __aexit__(self, *args):
            pass

        async def match_snapshot(self, dimension):
            self.polls += 1
            if self.polls > 1:
                raise ConnectionError("fixture disconnected")
            return frame()

        async def list_robots(self):
            return [dict(uuid="r1", name="", type="booster_k1", loaded=True, capabilities=CAP)]

        async def claim(self, robot):
            pass

        async def subscribe(self, robot, **kwargs):
            pass

        async def observations(self, robot):
            await asyncio.sleep(60)
            yield {}

        async def events(self):
            await asyncio.sleep(60)
            yield {}

        async def stop(self, robot):
            if websocket_close:
                raise ConnectionClosedError(None, None)
            raise ConnectionError("cleanup disconnected")

    monkeypatch.setattr(launcher, "AsyncClient", lambda **kwargs: Disconnected())
    root = Path(__file__).resolve().parents[2] / "examples/champion"
    metrics = tmp_path / "metrics.json"
    with pytest.raises(ConnectionError, match="fixture disconnected"):
        await launcher.run_agent(root, team=0, selectors=["r1"], metrics_file=metrics)
    saved = json.loads(metrics.read_text())
    assert saved["cleanup_errors"] == ["no close frame received or sent" if websocket_close else "cleanup disconnected"]
    assert saved["strategy_tick_errors"] == 0
