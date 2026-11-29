"""One v1 protocol, shared by the asyncio and synchronous clients."""
from __future__ import annotations

import asyncio
import concurrent.futures
import inspect
import json
import os
import time
from collections import defaultdict, deque
from pathlib import Path
from threading import Thread
from typing import Any, AsyncIterator, Callable, Iterator, Sequence
from websockets.asyncio.client import connect
from .types import Event, Observation, Robot, RobotModel, BodyPoseFrame

DEFAULT_EVENTS = ("recovery", "fall", "released", "chat")


class BridgeError(RuntimeError):
    def __init__(self, code: str, message: str):
        self.code = code
        super().__init__(f"{code}: {message}")


def discovery_path(bridge_file: str | Path | None = None) -> Path:
    return Path(bridge_file or os.environ.get("MINEPILOT_BRIDGE", "minepilot/bridge.json")).expanduser()


def _credentials(port: int | None, token: str | None, bridge_file: str | Path | None) -> tuple[int, str]:
    if port is None or token is None:
        config = json.loads(discovery_path(bridge_file).read_text())
        port = port if port is not None else config["port"]
        token = token if token is not None else config["token"]
    return int(port), token


class AsyncClient:
    """Connect explicitly or use ``async with``. A consumed token cannot be reused.

    With bridge_file discovery, each connect reads the newly rotated token. Requests
    are acknowledged on the server thread; an ack is not proof of physical motion.
    Observation queues hold up to 2048 samples per robot. Check queue_drops for slow
    consumers. Callbacks receive every decoded sample independently of iterators.
    """
    def __init__(self, port: int | None = None, token: str | None = None, *,
                 bridge_file: str | Path | None = None, timeout: float = 5.0):
        self.port, self.token, self.bridge_file, self.timeout = port, token, bridge_file, timeout
        self._socket: Any = None
        self._receiver: asyncio.Task | None = None
        self._pending: dict[int, asyncio.Future] = {}
        self._id = 0
        self._observations: dict[str, asyncio.Queue] = defaultdict(lambda: asyncio.Queue(2048))
        self._body_poses: dict[str, asyncio.Queue] = defaultdict(lambda: asyncio.Queue(2048))
        self._events: asyncio.Queue = asyncio.Queue(2048)
        self._latest: dict[str, Observation] = {}
        self._chat: deque[Event] = deque(maxlen=2048)
        self._callbacks: list[tuple[str | None, Callable]] = []
        self._body_callbacks: list[tuple[str | None, Callable]] = []
        self._callback_tasks: set[asyncio.Task] = set()
        self._closed = asyncio.Event()
        self.queue_drops = 0
        self.sequence_gaps = 0
        self.observations_received = 0
        self._sequence: dict[str, int] = {}
        self._body_sequence: dict[str, int] = {}
        self.body_pose_frames_received = 0
        self.body_pose_bytes_received = 0
        self.body_pose_sequence_gaps = 0
        self.body_pose_queue_drops = 0
        self.session: str | None = None
        self._connect_loop: asyncio.AbstractEventLoop | None = None
        self._connect_lock: asyncio.Lock | None = None

    async def connect(self) -> AsyncClient:
        loop = asyncio.get_running_loop()
        if self._connect_loop is not loop:
            self._connect_loop = loop
            self._connect_lock = asyncio.Lock()
        async with self._connect_lock:
            return await self._connect()

    async def _connect(self) -> AsyncClient:
        if self._socket is not None and not self._closed.is_set():
            return self
        if self._socket is not None:
            await self.close()
        port, token = _credentials(self.port, self.token, self.bridge_file)
        self._closed = asyncio.Event()
        self._sequence.clear()
        self._observations.clear()
        self._body_poses.clear()
        self._body_sequence.clear()
        self._latest.clear()
        self._chat.clear()
        self._events = asyncio.Queue(2048)
        self._socket = await connect(f"ws://127.0.0.1:{port}", proxy=None, open_timeout=self.timeout, max_queue=2048)
        self._receiver = asyncio.create_task(self._receive())
        try:
            self.session = (await self.request("hello", token=token))["session"]
        except BaseException:
            await self.close()
            raise
        return self

    async def __aenter__(self) -> AsyncClient:
        return await self.connect()

    async def __aexit__(self, *_: Any) -> None:
        await self.close()

    async def close(self) -> None:
        socket, self._socket = self._socket, None
        if socket is not None:
            await socket.close()
        if self._receiver is not None:
            await self._receiver
            self._receiver = None
        self._closed.set()
        if self._callback_tasks:
            await asyncio.gather(*self._callback_tasks, return_exceptions=True)

    async def request(self, message_type: str, **fields: Any) -> Any:
        if self._socket is None or self._closed.is_set():
            raise ConnectionError("MinePilot is disconnected")
        self._id += 1
        request_id = self._id
        future = asyncio.get_running_loop().create_future()
        self._pending[request_id] = future
        try:
            await self._socket.send(json.dumps({"v": 1, "id": request_id, "type": message_type, **fields}, allow_nan=False))
            return await asyncio.wait_for(future, self.timeout)
        finally:
            self._pending.pop(request_id, None)

    def _enqueue(self, queue: asyncio.Queue, value: Any, *, body_pose: bool = False) -> None:
        if queue.full():
            queue.get_nowait()
            if body_pose:
                self.body_pose_queue_drops += 1
            else:
                self.queue_drops += 1
        queue.put_nowait(value)

    async def _callback(self, callback: Callable, data: Observation | BodyPoseFrame) -> None:
        if inspect.iscoroutinefunction(callback):
            await callback(data)
        else:
            result = await asyncio.to_thread(callback, data)
            if inspect.isawaitable(result):
                await result

    async def _receive(self) -> None:
        failure: Exception = ConnectionError("Bridge connection closed")
        try:
            async for raw in self._socket:
                received_at = time.time_ns()
                message = json.loads(raw)
                if message.get("v") != 1:
                    raise BridgeError("version", "Unexpected server protocol")
                if "id" in message:
                    future = self._pending.get(message["id"])
                    if future is not None and not future.done():
                        if message["ok"]:
                            future.set_result(message["result"])
                        else:
                            future.set_exception(BridgeError(**message["error"]))
                elif message["type"] == "observation":
                    robot, data = message["robot"], message["data"]
                    previous = 0 if message["seq"] == 1 else self._sequence.get(robot, 0)
                    self.sequence_gaps += max(0, message["seq"] - previous - 1)
                    self._sequence[robot] = message["seq"]
                    self.observations_received += 1
                    self._latest[robot] = data
                    self._enqueue(self._observations[robot], data)
                    for selected, callback in self._callbacks:
                        if selected is None or selected == robot:
                            task = asyncio.create_task(self._callback(callback, data))
                            self._callback_tasks.add(task)
                            task.add_done_callback(self._callback_done)
                elif message["type"] == "body_pose":
                    robot, data = message["robot"], message["data"]
                    previous = 0 if message["seq"] == 1 else self._body_sequence.get(robot, 0)
                    self.body_pose_sequence_gaps += max(0, message["seq"] - previous - 1)
                    self._body_sequence[robot] = message["seq"]
                    data["received_at_unix_ns"] = received_at
                    data["json_bytes"] = len(raw.encode("utf-8"))
                    self.body_pose_frames_received += 1
                    self.body_pose_bytes_received += data["json_bytes"]
                    self._enqueue(self._body_poses[robot], data, body_pose=True)
                    for selected, callback in self._body_callbacks:
                        if selected is None or selected == robot:
                            task = asyncio.create_task(self._callback(callback, data))
                            self._callback_tasks.add(task)
                            task.add_done_callback(self._callback_done)
                elif message["type"] == "event":
                    self._enqueue(self._events, message)
                    if message["event"] == "chat":
                        self._chat.append(message)
        except Exception as exc:
            failure = exc
        finally:
            self._closed.set()
            for future in self._pending.values():
                if not future.done():
                    future.set_exception(failure)

    def _callback_done(self, task: asyncio.Task) -> None:
        self._callback_tasks.discard(task)
        if not task.cancelled() and task.exception() is not None:
            asyncio.get_running_loop().call_exception_handler({"message": "MinePilot observation callback failed", "exception": task.exception()})

    async def _next(self, queue: asyncio.Queue, timeout: float | None) -> Any:
        if not queue.empty():
            return queue.get_nowait()
        if self._closed.is_set():
            raise ConnectionError("Bridge connection closed")
        item = asyncio.create_task(queue.get())
        closed = asyncio.create_task(self._closed.wait())
        try:
            done, _ = await asyncio.wait((item, closed), timeout=timeout, return_when=asyncio.FIRST_COMPLETED)
            if item in done:
                return item.result()
            if closed in done:
                raise ConnectionError("Bridge connection closed")
            raise TimeoutError("No observation/event before timeout")
        finally:
            for task in (item, closed):
                if not task.done():
                    task.cancel()
            await asyncio.gather(item, closed, return_exceptions=True)

    async def list_robots(self) -> list[Robot]:
        return await self.request("robots.list")

    async def match_snapshot(self, dimension: str | None = None) -> dict[str, Any]:
        return await self.request("match.snapshot", **({"dimension": dimension} if dimension else {}))

    async def list_players(self) -> list[dict[str, Any]]:
        return await self.request("players.list")

    async def get_model(self, robot: str) -> RobotModel:
        return await self.request("robot.model", robot=robot)

    async def claim(self, robot: str) -> Robot:
        return await self.request("claim", robot=robot)

    async def release(self, robot: str) -> dict[str, Any]:
        return await self.request("release", robot=robot)

    async def walk(self, robot: str, vx: float = 0, vy: float = 0, yaw: float = 0) -> dict[str, Any]:
        return await self.request("walk", robot=robot, vx=vx, vy=vy, yaw=yaw)

    async def stop(self, robot: str) -> dict[str, Any]:
        return await self.walk(robot)

    async def shoot(self, robot: str, ball: str, heading: float, speed: float) -> dict[str, Any]:
        """Use an installed ball skill; heading is world X/-Z radians, speed is m/s."""
        return await self.request("shoot", robot=robot, ball=ball, heading=heading, speed=speed)

    async def football_capabilities(self, robot: str) -> dict[str, Any]:
        return await self.request("football.capabilities", robot=robot)

    async def football_models(self, robot: str) -> list[dict[str, Any]]:
        """Inspect candidate model provenance; entries do not grant executable capabilities."""
        return await self.request("football.models", robot=robot)

    async def motion_profiles(self, robot: str) -> dict[str, Any]:
        return await self.request("motion.profiles", robot=robot)

    async def football(self, robot: str, action: str, ball: str, heading: float, speed: float,
                       preferred_foot: int = 0) -> dict[str, Any]:
        """Request an advertised football action (including FANCY_FORWARD_KICK); renew within 500 ms."""
        return await self.request("football", robot=robot, action=action, ball=ball,
                                  heading=heading, speed=speed, foot=preferred_foot)

    async def cancel_football(self, robot: str) -> dict[str, Any]:
        return await self.request("football.cancel", robot=robot)

    async def head(self, robot: str, yaw: float, pitch: float) -> dict[str, Any]:
        return await self.request("head", robot=robot, yaw=yaw, pitch=pitch)

    async def recover(self, robot: str) -> dict[str, Any]:
        return await self.request("recover", robot=robot)

    async def chase(self, robot: str, target: Sequence[float]) -> dict[str, Any]:
        return await self.request("chase", robot=robot, target=list(target))

    async def name(self, robot: str, name: str) -> Robot:
        return await self.request("name", robot=robot, name=name)

    async def subscribe(self, robot: str, observation_hz: float = 20, events: Sequence[str] = DEFAULT_EVENTS, *, body_poses: bool = False) -> dict[str, Any]:
        # Reset on incoming seq=1, after all ordered frames from the previous subscription.
        return await self.request("subscribe", robot=robot, observation_hz=observation_hz, events=list(events), body_poses=body_poses)

    async def get_observation(self, robot: str) -> Observation:
        return await self.request("get_observation", robot=robot)

    async def next_observation(self, robot: str, timeout: float | None = None) -> Observation:
        return await self._next(self._observations[robot], timeout)

    async def observations(self, robot: str) -> AsyncIterator[Observation]:
        while True:
            try:
                yield await self.next_observation(robot)
            except ConnectionError:
                return

    def on_observation(self, callback: Callable, robot: str | None = None) -> Callable[[], None]:
        entry = (robot, callback)
        self._callbacks.append(entry)
        return lambda: self._callbacks.remove(entry)

    async def next_body_pose(self, robot: str, timeout: float | None = None) -> BodyPoseFrame:
        return await self._next(self._body_poses[robot], timeout)

    async def body_poses(self, robot: str) -> AsyncIterator[BodyPoseFrame]:
        while True:
            try:
                yield await self.next_body_pose(robot)
            except ConnectionError:
                return

    def on_body_pose(self, callback: Callable, robot: str | None = None) -> Callable[[], None]:
        entry = (robot, callback)
        self._body_callbacks.append(entry)
        return lambda: self._body_callbacks.remove(entry)

    async def next_event(self, timeout: float | None = None) -> Event:
        return await self._next(self._events, timeout)

    async def events(self) -> AsyncIterator[Event]:
        while True:
            try:
                yield await self.next_event()
            except ConnectionError:
                return

    async def read_chat(self, robot: str | None = None) -> list[Event]:
        selected = [event for event in self._chat if robot is None or event["robot"] == robot]
        remaining = [event for event in self._chat if robot is not None and event["robot"] != robot]
        self._chat.clear()
        self._chat.extend(remaining)
        return selected


class Client:
    """Synchronous facade with one receiving asyncio thread, safe for ordinary scripts.

    Construct then use ``with Client(...) as client`` or call connect/close explicitly.
    Callbacks run off the receiving thread and may issue synchronous requests.
    """
    def __init__(self, port: int | None = None, token: str | None = None, *, bridge_file: str | Path | None = None, timeout: float = 5.0):
        self._async = AsyncClient(port, token, bridge_file=bridge_file, timeout=timeout)
        self._loop = asyncio.new_event_loop()
        self._thread: Thread | None = None

    def _call(self, coroutine: Any) -> Any:
        if self._thread is None:
            coroutine.close()
            raise ConnectionError("Call connect() or enter the client context first")
        return asyncio.run_coroutine_threadsafe(coroutine, self._loop).result()

    def connect(self) -> Client:
        if self._thread is None:
            if self._loop.is_closed():
                self._loop = asyncio.new_event_loop()
            self._thread = Thread(target=self._loop.run_forever, name="minepilot-client", daemon=True)
            self._thread.start()
        try:
            self._call(self._async.connect())
        except BaseException:
            self.close()
            raise
        return self

    def __enter__(self) -> Client:
        return self.connect()

    def __exit__(self, *_: Any) -> None:
        self.close()

    def close(self) -> None:
        if self._thread is not None:
            try:
                self._call(self._async.close())
            finally:
                self._loop.call_soon_threadsafe(self._loop.stop)
                self._thread.join()
                self._thread = None
                self._loop.close()

    def list_robots(self) -> list[Robot]: return self._call(self._async.list_robots())
    def match_snapshot(self, dimension: str | None = None) -> dict[str, Any]: return self._call(self._async.match_snapshot(dimension))
    def list_players(self) -> list[dict[str, Any]]: return self._call(self._async.list_players())
    def get_model(self, robot: str) -> RobotModel: return self._call(self._async.get_model(robot))
    def claim(self, robot: str) -> Robot: return self._call(self._async.claim(robot))
    def release(self, robot: str) -> dict[str, Any]: return self._call(self._async.release(robot))
    def walk(self, robot: str, vx: float = 0, vy: float = 0, yaw: float = 0) -> dict[str, Any]: return self._call(self._async.walk(robot, vx, vy, yaw))
    def stop(self, robot: str) -> dict[str, Any]: return self._call(self._async.stop(robot))
    def shoot(self, robot: str, ball: str, heading: float, speed: float) -> dict[str, Any]: return self._call(self._async.shoot(robot, ball, heading, speed))
    def football_capabilities(self, robot: str) -> dict[str, Any]: return self._call(self._async.football_capabilities(robot))
    def football_models(self, robot: str) -> list[dict[str, Any]]: return self._call(self._async.football_models(robot))
    def motion_profiles(self, robot: str) -> dict[str, Any]: return self._call(self._async.motion_profiles(robot))
    def football(self, robot: str, action: str, ball: str, heading: float, speed: float, preferred_foot: int = 0) -> dict[str, Any]: return self._call(self._async.football(robot, action, ball, heading, speed, preferred_foot))
    def cancel_football(self, robot: str) -> dict[str, Any]: return self._call(self._async.cancel_football(robot))
    def head(self, robot: str, yaw: float, pitch: float) -> dict[str, Any]: return self._call(self._async.head(robot, yaw, pitch))
    def recover(self, robot: str) -> dict[str, Any]: return self._call(self._async.recover(robot))
    def chase(self, robot: str, target: Sequence[float]) -> dict[str, Any]: return self._call(self._async.chase(robot, target))
    def name(self, robot: str, name: str) -> Robot: return self._call(self._async.name(robot, name))
    def subscribe(self, robot: str, observation_hz: float = 20, events: Sequence[str] = DEFAULT_EVENTS, *, body_poses: bool = False) -> dict[str, Any]: return self._call(self._async.subscribe(robot, observation_hz, events, body_poses=body_poses))
    def get_observation(self, robot: str) -> Observation: return self._call(self._async.get_observation(robot))
    def next_observation(self, robot: str, timeout: float | None = None) -> Observation: return self._call(self._async.next_observation(robot, timeout))
    def next_event(self, timeout: float | None = None) -> Event: return self._call(self._async.next_event(timeout))
    def read_chat(self, robot: str | None = None) -> list[Event]: return self._call(self._async.read_chat(robot))
    def on_observation(self, callback: Callable, robot: str | None = None) -> Callable[[], None]: return self._async.on_observation(callback, robot)
    def next_body_pose(self, robot: str, timeout: float | None = None) -> BodyPoseFrame: return self._call(self._async.next_body_pose(robot, timeout))
    def on_body_pose(self, callback: Callable, robot: str | None = None) -> Callable[[], None]: return self._async.on_body_pose(callback, robot)
    def body_poses(self, robot: str) -> Iterator[BodyPoseFrame]:
        while True:
            try: yield self.next_body_pose(robot)
            except ConnectionError: return
    def observations(self, robot: str) -> Iterator[Observation]:
        while True:
            try: yield self.next_observation(robot)
            except ConnectionError: return
    def events(self) -> Iterator[Event]:
        while True:
            try: yield self.next_event()
            except ConnectionError: return
    @property
    def queue_drops(self) -> int: return self._async.queue_drops
    @property
    def sequence_gaps(self) -> int: return self._async.sequence_gaps
    @property
    def observations_received(self) -> int: return self._async.observations_received
    @property
    def body_pose_frames_received(self) -> int: return self._async.body_pose_frames_received
    @property
    def body_pose_bytes_received(self) -> int: return self._async.body_pose_bytes_received
    @property
    def body_pose_sequence_gaps(self) -> int: return self._async.body_pose_sequence_gaps
    @property
    def body_pose_queue_drops(self) -> int: return self._async.body_pose_queue_drops
