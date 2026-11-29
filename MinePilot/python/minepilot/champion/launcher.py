"""Launcher-only platform stand-ins and a nonblocking bridge transport pump."""
from __future__ import annotations

import asyncio
import importlib
import json
import logging
import os
from pathlib import Path
import sys
import threading
import time
from types import ModuleType
import uuid
from websockets.exceptions import ConnectionClosed

from ..client import AsyncClient, BridgeError
from .backend import MinePilotBackend
from .context import MinePilotContextSource


def resolve_robots(selectors, robots, frame, team):
    own = {p["uuid"]: p for p in frame["players"] if p["team"] == team + 1}
    available = {r["uuid"]: r for r in robots if r["loaded"] and r["uuid"] in own}
    selected = []
    for selector in selectors:
        candidates = [r for r in available.values() if r["uuid"] not in selected and
                      (selector in (r["uuid"], r.get("name"), r["type"]) or r["uuid"].startswith(selector))]
        if not candidates:
            raise ValueError(f"No unselected robot on team {team} matches {selector!r}")
        # Repeated type ids select successive numbered seats, not an arbitrary UUID order.
        candidates.sort(key=lambda r: own[r["uuid"]]["number"])
        exact = [r for r in candidates if selector in (r["uuid"], r.get("name"))]
        if len(exact) > 1 or not exact and len(candidates) > 1 and selector != candidates[0]["type"]:
            raise ValueError(f"Ambiguous robot selector {selector!r}")
        selected.append((exact or candidates)[0]["uuid"])
    return selected


class _Intents:
    """Strategy thread writes intents; only the asyncio loop performs bridge IO."""
    def __init__(self):
        self.lock = threading.RLock()
        self.commands = {}
        self.recoveries = set()

    def walk(self, robot, vx=0, vy=0, yaw=0):
        with self.lock:
            self.commands[robot] = (time.monotonic(), ("walk", vx, vy, yaw))

    def shoot(self, robot, ball, heading, speed):
        with self.lock:
            self.commands[robot] = (time.monotonic(), ("shoot", ball, heading, speed))

    def recover(self, robot):
        with self.lock:
            self.recoveries.add(robot)


class LoadedAgent:
    def __init__(self, agent, source, backends, namespace):
        self.agent, self.source, self.backends, self.namespace = agent, source, backends, namespace

    def start(self):
        self.agent.on_agent_activated()

    def close(self):
        try:
            self.agent.on_agent_close()
        finally:
            for handler in list(logging.getLogger().handlers):
                if type(handler).__module__.startswith(self.namespace + "."):
                    logging.getLogger().removeHandler(handler)
            for name in list(sys.modules):
                if name == self.namespace or name.startswith(self.namespace + "."):
                    del sys.modules[name]


def load_agent(agent_dir, *, team, robots, capabilities, sink, frame=None, clock=time.monotonic):
    """Import unchanged source under an isolated namespace; replace only platform injection points.

    No boosteros module is created. The temporary AgentBase module exists only while
    importing/constructing the agent. ROS/backend replacements live under this agent's
    private namespace, never as separately importable installed packages.
    """
    try:
        import tomllib
    except ImportError:  # Python 3.10
        import tomli as tomllib
    directory = Path(agent_dir).resolve()
    manifest = tomllib.loads((directory / "agent.toml").read_text())
    entry, class_name = manifest["entry"].split(":", 1)
    module_path = Path(entry)
    if module_path.is_absolute() or ".." in module_path.parts or module_path.suffix != ".py":
        raise ValueError("agent.toml entry must be a relative Python file")
    namespace = "_minepilot_champion_" + uuid.uuid4().hex
    package = ModuleType(namespace)
    package.__path__ = [str(directory)]
    sys.modules[namespace] = package
    platform = ModuleType("booster_agent_framework")

    class AgentFeatures:
        def __init__(self, **features):
            self.__dict__.update(features)

    class AgentBase:
        def __init__(self, features=None):
            self.features = features
            # A separate nonpropagating logger avoids recursion through the upstream log bridge.
            self.logger = logging.Logger(namespace)
            self.logger.addHandler(logging.StreamHandler())

    platform.AgentBase, platform.AgentFeatures = AgentBase, AgentFeatures
    original = sys.modules.get(platform.__name__)
    sys.modules[platform.__name__] = platform
    env = {"SOCCER_TEAM_ID": str(team + 1), "SOCCER_ROBOT_NAMES": ",".join(robots), "SOCCER_CONTROL_HZ": "30"}
    saved_env = {key: os.environ.get(key) for key in env}
    try:
        os.environ.update(env)
        prefix = namespace + "." + ".".join(module_path.with_suffix("").parts[:-1]) + ".framework"
        types = importlib.import_module(prefix + ".types")
        codec = importlib.import_module(prefix + ".game_codec")
        source = MinePilotContextSource(team=team, robots=robots, framework_types=types,
                                        game_decoder=codec.game_control_state_from_dict, clock=clock)
        if frame is not None:
            source.update(frame)
        backends = [MinePilotBackend(sink, robot, capabilities[robot], source=source, player_id=i + 1, clock=clock)
                    for i, robot in enumerate(robots)]
        ros = ModuleType(prefix + ".ros_source")
        ros.RosContextSource = lambda config: source
        backend = ModuleType(prefix + ".robot_backend")
        backend.RobotBackend = lambda player_id, robot_name: backends[player_id - 1]
        sys.modules[ros.__name__], sys.modules[backend.__name__] = ros, backend
        runtime_module = importlib.import_module(prefix + ".runtime")

        class BridgeRuntime(runtime_module.SoccerRuntime):
            tick_errors = 0
            strategy_ticks = 0

            def _build_context(self, now, dt):
                return source.context(now, dt)

            def _tick(self, now):
                self.strategy_ticks += 1
                try:
                    try:
                        super()._tick(now)
                    finally:
                        for handle in backends:
                            handle.tick()
                except Exception:
                    self.tick_errors += 1
                    raise

        runtime_module.SoccerRuntime = BridgeRuntime
        module = importlib.import_module(namespace + "." + ".".join(module_path.with_suffix("").parts))
        agent = getattr(module, class_name)()
        return LoadedAgent(agent, source, backends, namespace)
    except BaseException:
        for handler in list(logging.getLogger().handlers):
            if type(handler).__module__.startswith(namespace + "."):
                logging.getLogger().removeHandler(handler)
        for name in list(sys.modules):
            if name == namespace or name.startswith(namespace + "."):
                del sys.modules[name]
        raise
    finally:
        if original is None:
            sys.modules.pop(platform.__name__, None)
        else:
            sys.modules[platform.__name__] = original
        for key, value in saved_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value


async def run_agent(agent_dir, *, team, selectors, bridge_file=None, dimension=None,
                    until_half=False, metrics_file=None, stop_event=None, ready_event=None):
    """Own only the requested seats. A player takeover disables that backend until rerun."""
    metrics = {"commands": 0, "command_latency_ms_sum": 0., "command_errors": 0}
    stop_event = stop_event or asyncio.Event()
    async with AsyncClient(bridge_file=bridge_file) as client:
        frame = await client.match_snapshot(dimension)
        catalog = await client.list_robots()
        robots = resolve_robots(selectors, catalog, frame, team)
        caps = {r["uuid"]: r["capabilities"] for r in catalog if r["uuid"] in robots}
        sink = _Intents()
        loaded = None
        claimed = []
        tasks = []
        try:
            for robot in robots:
                await client.claim(robot)
                claimed.append(robot)
                await client.subscribe(robot, observation_hz=50)
            loaded = load_agent(agent_dir, team=team, robots=robots, capabilities=caps, sink=sink, frame=frame)
            first_half = frame["game"]["firstHalf"]

            async def observations(robot):
                async for observation in client.observations(robot):
                    pass  # Drain SDK queues; match.snapshot supplies the synchronized team view.

            async def events():
                async for event in client.events():
                    if event["event"] == "released":
                        for backend in loaded.backends:
                            if backend.robot == event["robot"]:
                                backend.active = False

            async def send(backend):
                while not stop_event.is_set() and backend.active:
                    started = time.monotonic()
                    with sink.lock:
                        at, command = sink.commands.get(backend.robot, (-float("inf"), ("walk", 0, 0, 0)))
                        recovery = backend.robot in sink.recoveries
                        sink.recoveries.discard(backend.robot)
                    # Independent transport watchdog covers stale GC and a hung strategy thread.
                    if not loaded.source.allowed(backend.robot, ball=command[0] == "shoot") or started - at > .5:
                        command = ("walk", 0, 0, 0)
                    try:
                        if recovery:
                            try:
                                await client.recover(backend.robot)
                            except BridgeError as error:
                                if error.code != "recovery_unavailable":
                                    raise
                        if command[0] == "shoot":
                            await client.shoot(backend.robot, *command[1:])
                        else:
                            await client.walk(backend.robot, *command[1:])
                        metrics["commands"] += 1
                        metrics["command_latency_ms_sum"] += (time.monotonic() - started) * 1000
                    except BridgeError as error:
                        if error.code in ("not_owner", "controlled"):
                            backend.active = False
                            break
                        metrics["command_errors"] += 1
                        raise
                    await asyncio.sleep(max(0., 1 / 30 - (time.monotonic() - started)))

            tasks = [asyncio.create_task(observations(robot)) for robot in robots]
            tasks += [asyncio.create_task(events())] + [asyncio.create_task(send(backend)) for backend in loaded.backends]
            loaded.start()
            if ready_event is not None:
                ready_event.set()
            while not stop_event.is_set():
                for task in tasks:
                    if task.done() and not task.cancelled() and task.exception() is not None:
                        raise task.exception()
                frame = await client.match_snapshot(dimension)
                loaded.source.update(frame)
                if until_half and (frame["game"]["state"] == "FINISHED" or frame["game"]["firstHalf"] != first_half):
                    break
                if not any(backend.active for backend in loaded.backends):
                    break
                await asyncio.sleep(1 / 30)
        finally:
            if loaded is not None:
                loaded.close()
                metrics.update(strategy_ticks=loaded.agent.runtime.strategy_ticks,
                               strategy_tick_errors=loaded.agent.runtime.tick_errors, control_hz=30)
            for task in tasks:
                task.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            cleanup_errors = []
            for robot in claimed:
                try:
                    await client.stop(robot)
                    await client.release(robot)
                except BridgeError as error:
                    if error.code != "not_owner":
                        cleanup_errors.append(str(error))
                except (ConnectionError, TimeoutError, OSError, ConnectionClosed) as error:
                    cleanup_errors.append(str(error))
            metrics.update(team=team, observations=client.observations_received, queue_drops=client.queue_drops,
                           sequence_gaps=client.sequence_gaps, final_frame=frame, cleanup_errors=cleanup_errors)
            metrics["average_command_latency_ms"] = metrics["command_latency_ms_sum"] / max(1, metrics["commands"])
            if metrics_file:
                Path(metrics_file).write_text(json.dumps(metrics, indent=2) + "\n")
    return metrics
