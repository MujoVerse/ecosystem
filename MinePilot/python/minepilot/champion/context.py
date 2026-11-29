"""Convert the existing bridge's read-only match view into team-frame snapshots."""
from __future__ import annotations

from dataclasses import replace
import math
import threading
import time

from . import types as default_types
from .game_codec import game_control_state_from_dict


def wrap(angle: float) -> float:
    return math.atan2(math.sin(angle), math.cos(angle))


class MinePilotContextSource:
    """Runtime ContextSource. ``update`` is fed by the launcher, never by strategy IO.

    CLI team 0/1 maps to protocol team 1/2. Minecraft X/-Z becomes planar X/Y;
    the team defending the positive X goal rotates both axes and heading by pi.
    Timestamps use one monotonic wall clock, including the two-second GC watchdog.
    """
    def __init__(self, client=None, *, team: int, robots=(), framework_types=None,
                 game_decoder=None, clock=time.monotonic):
        if team not in (0, 1):
            raise ValueError("team must be 0 or 1")
        self.client, self.team_id, self.robots = client, team + 1, tuple(robots)
        self.types = framework_types or default_types
        self.decode_game = game_decoder or game_control_state_from_dict
        self.clock = clock
        self._lock = threading.RLock()
        self._frame: dict | None = None
        self._game: default_types.GameControlState | None = None
        self._referee_key: tuple[object, int] | None = None
        self._received = -math.inf
        self._pose_seen: dict[str, tuple[int, float]] = {}
        self._ball_seen = -math.inf
        self._native_step: int | None = None

    def start(self):
        pass

    def stop(self):
        pass

    def update(self, frame: dict, received_at: float | None = None):
        now = self.clock() if received_at is None else received_at
        with self._lock:
            key = (frame.get("match_id"), frame["referee_sequence"])
            if key != self._referee_key:
                self._game = replace(self.decode_game(frame["game"]), last_seen_at=now)
                self._referee_key = key
            if frame["native_step"] != self._native_step:
                self._ball_seen = now
                self._native_step = frame["native_step"]
            for player in frame["players"]:
                obs = player.get("observation")
                if obs is not None:
                    previous = self._pose_seen.get(player["uuid"])
                    step = obs["native_step"]
                    if previous is None or previous[0] != step:
                        self._pose_seen[player["uuid"]] = (step, now)
            self._frame, self._received = frame, now

    def refresh(self):
        """Explicit synchronous convenience for tests and scripts (outside play())."""
        self.update(self.client.match_snapshot())

    @property
    def referee_fresh(self) -> bool:
        with self._lock:
            return self._game is not None and self.clock() - self._game.last_seen_at <= 2.0

    @property
    def frame(self):
        with self._lock:
            return self._frame

    def allowed(self, robot: str, *, ball: bool = False) -> bool:
        with self._lock:
            game, frame = self._game, self._frame
            if game is None or frame is None or not self.referee_fresh:
                return False
            phase = game.state.value
            if game.stopped or game.game_phase.value == "TIMEOUT" or phase not in ("READY", "PLAYING"):
                return False
            if ball and phase != "PLAYING":
                return False
            p = next((p for p in frame["players"] if p["uuid"] == robot), None)
            if p is None or p["team"] != self.team_id:
                return False
            state = game.get_player_state(self.team_id, p["number"])
            return state is not None and state.penalty.value == "NONE" and state.secs_till_unpenalised == 0

    def observation(self, robot: str):
        with self._lock:
            if self._frame is None:
                return None
            return next((p.get("observation") for p in self._frame["players"] if p["uuid"] == robot), None)

    def get_snapshot(self):
        with self._lock:
            t, frame, now = self.types, self._frame, self.clock()
            if frame is None:
                return t.WorldSnapshot()
            # GC team order is the native defended-side order and changes at halftime.
            sign = 1 if frame["game"]["teams"][0]["teamNumber"] == self.team_id else -1
            cx, _, cz = frame["center"]

            def position(point):
                return sign * (point[0] - cx), -sign * (point[2] - cz)

            teammates, opponents = {}, {}
            # A stalled match feed expires as one snapshot. The unchanged upstream
            # dispatcher drops players without poses before calling support().
            feed_fresh = now - self._received < 1.5
            own_roster = sorted((p for p in frame["players"] if p["team"] == self.team_id), key=lambda p: p["number"])
            ordered = list(self.robots) + [p["uuid"] for p in own_roster if p["uuid"] not in self.robots]
            own_order = {robot: i + 1 for i, robot in enumerate(ordered)}
            for p in frame["players"]:
                own = p["team"] == self.team_id
                pid = own_order.get(p["uuid"], p["number"]) if own else p["number"]
                obs = p.get("observation")
                seen = self._pose_seen.get(p["uuid"], (0, -math.inf))[1]
                pose = None
                if feed_fresh and obs is not None and now - seen <= 2:
                    x, y = position(obs["root_position"])
                    pose = t.Pose2D(x, y, wrap(obs["yaw"] + (math.pi if sign < 0 else 0)))
                (teammates if own else opponents)[pid] = t.RobotState(pid, pose, seen)
            ball = None
            if feed_fresh and frame.get("ball") is not None and now - self._ball_seen <= 1.5:
                x, y = position(frame["ball"])
                ball = t.BallState(x, y, self._ball_seen, 1.0)
            if ball is None:
                # The upstream support dispatcher assumes a ball for every posed
                # player, including fresh feeds with an unloaded or frozen ball.
                teammates = {pid: replace(player, pose=None) for pid, player in teammates.items()}
                opponents = {pid: replace(player, pose=None) for pid, player in opponents.items()}
            game = self._game if self.referee_fresh else None
            if game is not None and self.robots:
                numbered = {p["uuid"]: p["number"] for p in frame["players"] if p["team"] == self.team_id}
                order = [numbered[robot] for robot in ordered]
                own_team = game.get_team_state(self.team_id)
                if own_team is None:
                    raise ValueError(f"Match referee state omits own team {self.team_id}")
                # The protocol defines player IDs by the caller's ordered own-robot list.
                remaining = [n for n in range(1, len(own_team.players) + 1) if n not in order]
                team = replace(own_team, players=tuple(own_team.players[n-1] for n in order + remaining),
                               goalkeeper=order.index(own_team.goalkeeper)+1 if own_team.goalkeeper in order else 0)
                game = replace(game, teams=tuple(team if t.team_number == self.team_id else t for t in game.teams))
            return t.WorldSnapshot(game=game, ball=ball, teammates=teammates, opponents=opponents)

    def context(self, now: float, dt: float):
        with self._lock:
            snap = self.get_snapshot()
            field = self.types.ADULT_FIELD_DIMENSIONS if self._frame is None else self.types.FieldDimensions(**self._frame["field"])
            return self.types.Context(now, dt, self.team_id, field, snap.game, snap.ball, snap.teammates, snap.opponents)
