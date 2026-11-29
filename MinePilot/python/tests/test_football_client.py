import asyncio
from unittest.mock import AsyncMock

import pytest
from minepilot import Client, BridgeError
from minepilot.client import AsyncClient
from minepilot.testing import FakeServer, T2


def test_typed_football_queries_requests_and_cancel_preserve_wire_fields():
    async def run():
        client = AsyncClient()
        client.request = AsyncMock(return_value={})
        await client.football_capabilities("robot")
        client.request.assert_awaited_with("football.capabilities", robot="robot")
        await client.football_models("robot")
        client.request.assert_awaited_with("football.models", robot="robot")
        await client.motion_profiles("robot")
        client.request.assert_awaited_with("motion.profiles", robot="robot")
        await client.football("robot", "PASS", "ball", .3, 2, 1)
        client.request.assert_awaited_with("football", robot="robot", action="PASS", ball="ball",
                                          heading=.3, speed=2, foot=1)
        await client.cancel_football("robot")
        client.request.assert_awaited_with("football.cancel", robot="robot")
    asyncio.run(run())


def test_query_and_ownership_boundaries_with_kinematic_fake(tmp_path):
    with FakeServer(bridge_file=tmp_path / "bridge.json") as server:
        with Client(bridge_file=server.bridge_file) as client:
            assert client.football_capabilities(T2) == {"actions": {}}
            assert client.football_models(T2) == []
            assert client.motion_profiles(T2)["selected"] == "default"
            with pytest.raises(BridgeError, match="not_owner"):
                client.cancel_football(T2)
            client.claim(T2)
            with pytest.raises(BridgeError, match="unsupported"):
                client.football(T2, "PASS", "ball", 0, 2)
            assert client.cancel_football(T2) == {"cancelled": True}
