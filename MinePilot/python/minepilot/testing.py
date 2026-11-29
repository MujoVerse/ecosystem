"""Local protocol fake for SDK tests. This is a kinematic fake, not MuJoCo."""
from __future__ import annotations

import asyncio
import json
import hashlib
import math
import secrets
import threading
import time
from copy import deepcopy
from pathlib import Path
from typing import Any
from websockets.asyncio.server import serve
from websockets.exceptions import ConnectionClosed

T2 = "00000000-0000-0000-0000-000000000002"
G1 = "00000000-0000-0000-0000-000000000001"


class FakeServer:
    """Owns a loopback WebSocket thread; usable in both sync and async pytest tests.

    Use token/port or bridge_file, and player_interrupt/disconnect_clients/fall to
    exercise authority loss and recovery without running Minecraft.
    """
    def __init__(self, *, bridge_file: str | Path | None = None):
        self.port = 0
        self.token = secrets.token_urlsafe(32)
        self.bridge_file = Path(bridge_file) if bridge_file else None
        self._loop: asyncio.AbstractEventLoop | None = None
        self._thread: threading.Thread | None = None
        self._sockets: set[Any] = set()
        self._owners: dict[str, Any] = {}
        self._subscriptions: dict[Any, dict] = {}
        self._commands: dict[str, tuple] = {}
        self._targets: dict[str, list] = {}
        self._observations: dict[str, dict] = {}
        self._robots: dict[str, dict] = {}
        self._step = 0
        for robot, kind in ((T2, "t2"), (G1, "g1")):
            caps = dict(minimumForward=-1.5 if kind == "t2" else 0, maximumForward=3 if kind == "t2" else 1.5,
                        maximumLateral=1 if kind == "t2" else 0, maximumYawRate=2 if kind == "t2" else 1,
                        minimumHeadYaw=-1.134 if kind == "t2" else 0, maximumHeadYaw=1.134 if kind == "t2" else 0,
                        minimumHeadPitch=-.349 if kind == "t2" else 0, maximumHeadPitch=.436 if kind == "t2" else 0,
                        shooting=False, minimumShotSpeed=0, maximumShotSpeed=0)
            self._robots[robot] = dict(uuid=robot, name="", type=kind, position=[0, 1, 0],
                                       dimension="minecraft:overworld", loaded=True, capabilities=caps, controlled_by="none")
            self._observations[robot] = dict(robot=robot, root_position=[0., 1., 0.], yaw=0., local_vx=0., local_vy=0.,
                upright=1., physics_steps=0, world_substeps=0, native_step=0, native_time=0., head_yaw=0., head_pitch=0., yaw_rate=0.,
                recovery=dict(state="READY", available=False, ownsBody=False, variant="", policySteps=0, message=""), proprioception=None)

    def start(self) -> FakeServer:
        ready = threading.Event()
        self._loop = asyncio.new_event_loop()
        def run() -> None:
            asyncio.set_event_loop(self._loop)
            self._loop.run_until_complete(self._start())
            ready.set()
            self._loop.run_forever()
            self._loop.close()
        self._thread = threading.Thread(target=run, daemon=True, name="minepilot-fake")
        self._thread.start()
        if not ready.wait(5):
            raise RuntimeError("FakeServer failed to start")
        return self

    async def _start(self) -> None:
        self._server = await serve(self._handle, "127.0.0.1", 0)
        self.port = self._server.sockets[0].getsockname()[1]
        self._write_discovery()
        self._ticker = asyncio.create_task(self._tick())

    def _write_discovery(self) -> None:
        if self.bridge_file:
            self.bridge_file.parent.mkdir(parents=True, exist_ok=True)
            self.bridge_file.write_text(json.dumps(dict(v=1, host="127.0.0.1", port=self.port, token=self.token)))
            self.bridge_file.chmod(0o600)

    def __enter__(self) -> FakeServer:
        return self.start()

    def __exit__(self, *_: Any) -> None:
        self.close()

    async def __aenter__(self) -> FakeServer:
        return await asyncio.to_thread(self.start)

    async def __aexit__(self, *_: Any) -> None:
        await asyncio.to_thread(self.close)

    def _call(self, coroutine: Any) -> Any:
        return asyncio.run_coroutine_threadsafe(coroutine, self._loop).result(5)

    def close(self) -> None:
        if self._thread is None:
            return
        async def shutdown() -> None:
            self._ticker.cancel()
            await asyncio.gather(self._ticker, return_exceptions=True)
            self._server.close()
            await self._server.wait_closed()
        self._call(shutdown())
        self._loop.call_soon_threadsafe(self._loop.stop)
        self._thread.join(5)
        self._thread = None

    async def _send(self, socket: Any, message: dict) -> None:
        try:
            await socket.send(json.dumps({"v": 1, **message}, allow_nan=False))
        except ConnectionClosed:
            pass

    async def _event(self, robot: str, event: str, data: dict, owner: Any = None) -> None:
        for socket in list(self._sockets):
            subscription = self._subscriptions[socket].get(robot)
            if socket == owner or subscription and event in subscription["events"]:
                await self._send(socket, dict(type="event", robot=robot, event=event, data=data))

    async def _release(self, robot: str, reason: str) -> None:
        owner = self._owners.pop(robot, None)
        self._robots[robot]["controlled_by"] = "none"
        self._commands.pop(robot, None)
        self._targets.pop(robot, None)
        await self._event(robot, "released", dict(reason=reason), owner)

    async def _handle(self, socket: Any) -> None:
        authenticated = False
        try:
            async for raw in socket:
                request_id = None
                try:
                    request = json.loads(raw)
                    request_id = request["id"]
                    if request["v"] != 1:
                        raise ValueError("version:Only v=1 is supported")
                    if not authenticated:
                        if request["type"] != "hello" or not secrets.compare_digest(request.get("token", ""), self.token):
                            raise ValueError("auth:First message must contain the unused token")
                        authenticated = True
                        self.token = secrets.token_urlsafe(32)
                        self._write_discovery()
                        self._sockets.add(socket)
                        self._subscriptions[socket] = {}
                        result = dict(session=secrets.token_hex(8), protocol=1, command_timeout_ms=500)
                    else:
                        result = await self._request(socket, request)
                    await self._send(socket, dict(id=request_id, ok=True, result=result))
                except (KeyError, ValueError, TypeError) as exc:
                    code, _, message = str(exc).partition(":")
                    await self._send(socket, dict(id=request_id, ok=False, error=dict(code=code, message=message)))
                    if not authenticated:
                        await socket.close(1008, "Authentication failed")
        except ConnectionClosed:
            pass
        finally:
            for robot, owner in list(self._owners.items()):
                if owner == socket:
                    await self._release(robot, "Disconnected")
            self._sockets.discard(socket)
            self._subscriptions.pop(socket, None)

    async def _request(self, socket: Any, request: dict) -> Any:
        op = request["type"]
        if op == "robots.list":
            return list(self._robots.values())
        if op == "players.list":
            return [dict(uuid="player", name="Steve", position=[3., 0., 3.], dimension="minecraft:overworld")]
        robot = request["robot"]
        if robot not in self._robots:
            raise ValueError("robot_unavailable:Robot is not loaded")
        if op == "robot.model":
            return self._model(robot)
        if op == "football.capabilities":
            return {"actions": {}}
        if op == "football.models":
            return []
        if op == "motion.profiles":
            return {"selected": "default", "profiles": [{"id": "default", "policy": "policy.json",
                                                          "footballProvider": "default"}]}
        if op == "claim":
            if robot in self._owners and self._owners[robot] != socket:
                raise ValueError("controlled:Robot already has a controller")
            self._owners[robot] = socket
            self._robots[robot]["controlled_by"] = "agent"
            return self._robots[robot]
        if op == "subscribe":
            hz = request.get("observation_hz", 20)
            body_poses = request.get("body_poses", False)
            if not isinstance(body_poses, bool) or not 0 <= hz <= 50 or set(request.get("events", [])) - {"chat", "fall", "recovery", "released"}:
                raise ValueError("invalid_request:Invalid subscription")
            self._subscriptions[socket][robot] = dict(hz=hz, events=request.get("events", []), next=0., seq=0, body_poses=body_poses, body_seq=0)
            return dict(observation_hz=hz, events=request.get("events", []), body_poses=body_poses, body_pose_hz=500 if body_poses else 0, body_pose_phase='before_physics_step')
        if op == "get_observation":
            return self._observations[robot]
        if self._owners.get(robot) != socket:
            raise ValueError("not_owner:Claim this robot first")
        if op == "release":
            await self._release(robot, "Agent released")
            return dict(released=True)
        if op == "name":
            import re
            name = request["name"]
            if not re.fullmatch(r"[\w-]{1,32}", name):
                raise ValueError("invalid_request:Invalid name")
            if any(r["name"].casefold() == name.casefold() for key, r in self._robots.items() if key != robot):
                raise ValueError("name_conflict:Name already in use")
            self._robots[robot]["name"] = name
            return self._robots[robot]
        caps = self._robots[robot]["capabilities"]
        if op == "football":
            raise ValueError("unsupported:Kinematic fake has no executable football skill")
        if op == "football.cancel":
            self._targets.pop(robot, None)
            self._commands.pop(robot, None)
            return {"cancelled": True}
        if op == "walk":
            values = [float(request[k]) for k in ("vx", "vy", "yaw")]
            if not all(math.isfinite(v) for v in values):
                raise ValueError("invalid_request:Command must be finite")
            vx = max(caps["minimumForward"], min(caps["maximumForward"], values[0]))
            vy = max(-caps["maximumLateral"], min(caps["maximumLateral"], values[1]))
            yaw = max(-caps["maximumYawRate"], min(caps["maximumYawRate"], values[2]))
            self._targets.pop(robot, None)
            self._commands[robot] = vx, vy, yaw, time.monotonic() + .5
            return dict(vx=vx, vy=vy, yaw=yaw, expires_ms=500)
        if op == "head":
            if caps["maximumHeadYaw"] == 0:
                raise ValueError("unsupported:Robot has no head control")
            self._observations[robot]["head_yaw"] = max(caps["minimumHeadYaw"], min(caps["maximumHeadYaw"], request["yaw"]))
            self._observations[robot]["head_pitch"] = max(caps["minimumHeadPitch"], min(caps["maximumHeadPitch"], request["pitch"]))
            return dict(accepted=True)
        if op == "chase":
            target = request["target"]
            if len(target) != 3 or not all(math.isfinite(v) for v in target):
                raise ValueError("invalid_request:target needs three finite values")
            self._targets[robot] = target
            return dict(accepted=True)
        if op == "recover":
            if not self._observations[robot]["recovery"]["available"] or robot == G1:
                raise ValueError("recovery_unavailable:No recovery available")
            self._commands.pop(robot, None)
            self._targets.pop(robot, None)
            self._observations[robot]["recovery"].update(state="RECOVERING", available=False, ownsBody=True)
            await self._event(robot, "recovery", dict(recovery=self._observations[robot]["recovery"]))
            return dict(accepted=True)
        raise ValueError("unknown_type:Unknown message type")

    def _model(self, robot: str) -> dict:
        kind = self._robots[robot]['type']
        root = 'trunk' if robot == T2 else 'pelvis'
        identity = hashlib.sha256(f'fake/{kind}'.encode()).hexdigest()
        return dict(robot=robot, asset_id=kind, model_id=identity, mjcf_sha256=identity,
                    mjcf_path=f'/fake/{kind}/model.xml', root_body=root,
                    body_names=[root, 'left_ankle_roll_link', 'right_ankle_roll_link'],
                    joint_names=['floating_base_joint', 'left_ankle_roll_joint', 'right_ankle_roll_joint'],
                    mjcf_inputs={'model.xml': identity}, name_order='mjcf_depth_first',
                    frame='mujoco_world_z_up', quaternion_order='wxyz', body_pose_phase='before_physics_step', physics_dt=.002, body_pose_hz=500)

    def _body_frame(self, robot: str, step: int) -> dict:
        state, model = self._observations[robot], self._model(robot)
        x, y, z = state['root_position']
        bodies = [dict(name=name, position=[x, -z + (0 if i == 0 else .1 if i == 1 else -.1), y - (0 if i == 0 else 1)],
                       quaternion=[math.cos(state['yaw']/2), 0, 0, math.sin(state['yaw']/2)])
                  for i, name in enumerate(model['body_names'])]
        return dict(robot=robot, model_id=model['model_id'], dimension=self._robots[robot]['dimension'], native_step=step, sim_time=step*.002,
                    sampled_at_unix_ns=time.time_ns(), frame='mujoco_world_z_up', quaternion_order='wxyz',
                    phase='before_physics_step', scene_anchor_mc=[0, 0, 0], bodies=bodies)

    async def _tick(self) -> None:
        started = time.monotonic()
        while True:
            await asyncio.sleep(.02)
            self._step += 10
            now = time.monotonic()
            for robot, observation in self._observations.items():
                vx, vy, yaw, expires = self._commands.get(robot, (0, 0, 0, 0))
                if now > expires:
                    vx = vy = yaw = 0
                if robot in self._targets:
                    target = self._targets[robot]
                    dx, dz = target[0]-observation["root_position"][0], target[2]-observation["root_position"][2]
                    angle = math.atan2(-dz, dx)
                    error = math.atan2(math.sin(angle-observation["yaw"]), math.cos(angle-observation["yaw"]))
                    vx, vy, yaw = (min(.5, math.hypot(dx, dz)), 0, max(-1, min(1, error*3))) if math.hypot(dx, dz) > .2 else (0, 0, 0)
                if observation["recovery"]["ownsBody"]:
                    vx = vy = yaw = 0
                heading = observation["yaw"]
                observation["root_position"][0] += .02 * (math.cos(heading)*vx-math.sin(heading)*vy)
                observation["root_position"][2] += .02 * (-math.sin(heading)*vx-math.cos(heading)*vy)
                observation.update(yaw=heading+.02*yaw, local_vx=vx, local_vy=vy, yaw_rate=yaw,
                    physics_steps=self._step, world_substeps=self._step, native_step=self._step, native_time=now-started)
                self._robots[robot]["position"] = observation["root_position"].copy()
            for socket, subscriptions in list(self._subscriptions.items()):
                for robot, sub in subscriptions.items():
                    if sub["hz"] and now >= sub["next"]:
                        sub["next"] = now + 1/sub["hz"] - 1e-4
                        sub["seq"] += 1
                        await self._send(socket, dict(type="observation", robot=robot, seq=sub["seq"], data=self._observations[robot]))
                    if sub['body_poses']:
                        # Ten 2 ms fake boundaries in each 20 ms transport batch.
                        for step in range(self._step - 10, self._step):
                            sub['body_seq'] += 1
                            await self._send(socket, dict(type='body_pose', robot=robot, seq=sub['body_seq'], data=self._body_frame(robot, step)))

    def player_interrupt(self, robot: str = T2) -> None:
        async def interrupt() -> None:
            await self._release(robot, "Player takeover")
            self._owners[robot] = "player"
            self._robots[robot]["controlled_by"] = "player"
        self._call(interrupt())

    def player_release(self, robot: str = T2) -> None:
        self._call(self._release(robot, "Driver left"))

    def disconnect_clients(self) -> None:
        async def disconnect() -> None:
            for socket in list(self._sockets):
                # Do not wait for a handshake on the caller's potentially blocked asyncio loop.
                asyncio.create_task(socket.close(1001, "Simulated disconnect"))
        self._call(disconnect())

    def fall(self, robot: str = T2) -> None:
        async def fall() -> None:
            self._observations[robot]["upright"] = .2
            self._observations[robot]["recovery"].update(state="FALLEN", available=robot == T2, ownsBody=False)
            await self._event(robot, "fall", deepcopy(self._observations[robot]))
        self._call(fall())

    def chat(self, robot: str = T2, message: str = "@robot go to 3 0 3") -> None:
        self._call(self._event(robot, "chat", dict(player="player", name="Steve", message=message)))
