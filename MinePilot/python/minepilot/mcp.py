"""Optional official MCP SDK stdio adapter: ``python -m minepilot.mcp``."""
from __future__ import annotations

import argparse
from contextlib import asynccontextmanager
from typing import Any
from .client import AsyncClient


class ToolLayer:
    """The same tool implementation is exercised directly and via FastMCP."""
    def __init__(self, client: AsyncClient):
        self.client = client

    async def list_robots(self) -> list[dict[str, Any]]:
        await self.client.connect()
        return await self.client.list_robots()

    async def claim(self, robot: str) -> dict[str, Any]:
        await self.client.connect()
        result = await self.client.claim(robot)
        await self.client.subscribe(robot, 20)
        return result

    async def walk(self, robot: str, vx: float = 0, vy: float = 0, yaw: float = 0) -> dict[str, Any]:
        """Set body velocity for at most 0.5 s. Refresh while walking; use chase for a longer task."""
        await self.client.connect()
        return await self.client.walk(robot, vx, vy, yaw)

    async def stop(self, robot: str) -> dict[str, Any]:
        await self.client.connect()
        return await self.client.stop(robot)

    async def recover(self, robot: str) -> dict[str, Any]:
        await self.client.connect()
        return await self.client.recover(robot)

    async def chase(self, robot: str, target: list[float]) -> dict[str, Any]:
        """Walk toward a loaded flat-ground [x,y,z] point; stops on arrival or loss of authority."""
        await self.client.connect()
        return await self.client.chase(robot, target)

    async def get_observation(self, robot: str) -> dict[str, Any]:
        await self.client.connect()
        return await self.client.get_observation(robot)

    async def read_chat(self, robot: str | None = None) -> list[dict[str, Any]]:
        """Drain player @mentions for claimed robots, received since the preceding read."""
        await self.client.connect()
        return await self.client.read_chat(robot)


def create_server(client: AsyncClient | None = None, **client_options: Any) -> Any:
    try:
        from mcp.server.fastmcp import FastMCP
    except ImportError as exc:
        raise ImportError("Install the MCP extra: uv pip install 'minepilot[mcp]'") from exc
    layer = ToolLayer(client or AsyncClient(**client_options))
    @asynccontextmanager
    async def lifespan(_: Any):
        try:
            yield {"tools": layer}
        finally:
            await layer.client.close()
    app = FastMCP("MinePilot", lifespan=lifespan)
    for name in ("list_robots", "claim", "walk", "stop", "recover", "chase", "get_observation", "read_chat"):
        app.tool(name=name)(getattr(layer, name))
    return app


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bridge-file")
    parser.add_argument("--port", type=int)
    parser.add_argument("--token")
    args = parser.parse_args()
    create_server(port=args.port, token=args.token, bridge_file=args.bridge_file).run(transport="stdio")


if __name__ == "__main__":
    main()
