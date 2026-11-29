"""One semantic backend per robot. Kick uses an installed skill or a walking push."""
from __future__ import annotations

import math
import time

from .context import wrap


class MinePilotBackend:
    def __init__(self, client, robot: str, capabilities: dict, *, source=None,
                 player_id: int = 1, clock=time.monotonic):
        self.client, self.robot, self.capabilities = client, robot, capabilities
        self.source, self.player_id, self.clock = source, player_id, clock
        self._mode = "prepare"
        self._kick = None
        self._pushing = False
        self._last_get_up = -math.inf
        self.active = True

    @property
    def mode(self):
        if not self.active:
            return None
        return "prepare" if self.fall_down_state not in (None, "normal") else self._mode

    @property
    def fall_down_state(self):
        obs = self.source.observation(self.robot) if self.source else None
        if obs is None:
            return None
        recovery = obs.get("recovery", {})
        state = recovery.get("state", "READY")
        return "normal" if obs["upright"] >= .5 and state == "READY" else state.lower() if state != "READY" else "fallen"

    @property
    def fall_down_recoverable(self):
        obs = self.source.observation(self.robot) if self.source else None
        return bool(obs and obs.get("recovery", {}).get("available", False))

    def _allowed(self, *, ball=False):
        return self.active and self.mode == "walk" and (self.source is None or self.source.allowed(self.robot, ball=ball))

    def _walk(self, vx, vy, yaw):
        cap = self.capabilities
        vx = max(cap["minimumForward"], min(cap["maximumForward"], vx))
        vy = max(-cap["maximumLateral"], min(cap["maximumLateral"], vy))
        yaw = max(-cap["maximumYawRate"], min(cap["maximumYawRate"], yaw))
        self.client.walk(self.robot, vx, vy, yaw)

    def set_velocity(self, vx, vy, vyaw):
        if self._kick is not None:
            return
        if self._allowed():
            self._walk(vx, vy, vyaw)
        elif self.active:
            self._walk(0, 0, 0)

    def request_mode(self, mode):
        # Minecraft exposes semantic WALK/stop, not the hardware's gait/mode service.
        if mode != self._mode:
            self.release_kick()
            self._mode = mode
            if mode != "walk" and self.active:
                self._walk(0, 0, 0)

    def get_up(self):
        now = self.clock()
        if self.active and now - self._last_get_up >= 1:
            self._last_get_up = now
            self.release_kick()
            self.client.recover(self.robot)

    def kick(self, direction, power, ball_x, ball_y):
        if not self._allowed(ball=True):
            self.release_kick()
            return
        pose = None if self.source is None else self.source.get_snapshot().teammates.get(self.player_id)
        pose = None if pose is None else pose.pose
        if self.source is not None and pose is None:
            self.release_kick()
            return
        heading = direction + (pose.theta if pose else 0)
        if self._kick is None:
            self._pushing = False
        self._kick = (heading, max(1., min(10., power)), ball_x, ball_y)
        self.tick()

    def tick(self):
        """Called at control cadence, including when a strategy retains its kick intent."""
        if not self.active:
            return
        if not self._allowed():
            self._kick = None
            self._pushing = False
            self._walk(0, 0, 0)
            return
        if self._kick is None:
            return
        if not self._allowed(ball=True):
            self.release_kick()
            return
        heading, power, bx, by = self._kick
        theta = 0.
        if self.source is not None:
            snap = self.source.get_snapshot()
            own = snap.teammates.get(self.player_id)
            if snap.ball is None or own is None or own.pose is None:
                self.release_kick()
                return
            theta = own.pose.theta
            dx, dy = snap.ball.x - own.pose.x, snap.ball.y - own.pose.y
            bx, by = dx * math.cos(theta) + dy * math.sin(theta), -dx * math.sin(theta) + dy * math.cos(theta)
        direction = wrap(heading - theta)
        if self.capabilities.get("shooting", False):
            frame = None if self.source is None else self.source.frame
            if frame is None:
                self.release_kick()
                return
            # Team-frame absolute heading -> Minecraft world X/-Z heading.
            world_heading = wrap(heading + (math.pi if frame["game"]["teams"][0]["teamNumber"] != self.source.team_id else 0))
            low, high = self.capabilities["minimumShotSpeed"], self.capabilities["maximumShotSpeed"]
            speed = low + (high - low) * (power - 1) / 9
            self.client.shoot(self.robot, frame["ball_id"], world_heading, speed)
            return
        ux, uy = math.cos(direction), math.sin(direction)
        behind_x, behind_y = bx - .42 * ux, by - .42 * uy
        along, cross = bx * ux + by * uy, -bx * uy + by * ux
        if not self._pushing and math.hypot(behind_x, behind_y) < .23:
            if abs(direction) >= .4:
                # At the ball's staging point, finish facing the requested shot.
                # Steering at a vanishing position error can never align this yaw.
                self._walk(0, 0, direction * 1.6)
                return
            self._pushing = True
        if self._pushing and (along < -.12 or abs(cross) > .4):
            self._pushing = False
        tx, ty = (bx + .55 * ux, by + .55 * uy) if self._pushing else (behind_x, behind_y)
        # Circle to a point behind the ball instead of pushing it from the wrong side.
        if not self._pushing and along < .1 and math.hypot(bx, by) < .9:
            side = 1 if cross >= 0 else -1
            tx, ty = behind_x - side * uy * .55, behind_y + side * ux * .55
        error = direction if self._pushing else math.atan2(ty, tx)
        speed = self.capabilities["maximumForward"] * power / 10 if self._pushing else min(.65, math.hypot(tx, ty))
        forward = max(0., math.cos(error)) * speed
        if abs(error) > .7:
            forward = 0.
        lateral = max(-.25, min(.25, ty * .8)) if abs(error) < .7 else 0.
        self._walk(forward, lateral, error * 1.6)

    def release_kick(self):
        active = self._kick is not None
        self._kick, self._pushing = None, False
        if active and self.active:
            self._walk(0, 0, 0)

    def close(self):
        if self.active:
            self._kick = None
            self._walk(0, 0, 0)
            self.active = False
