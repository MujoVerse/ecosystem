import asyncio
import pytest
from minepilot import AsyncClient
from minepilot.mcp import ToolLayer, create_server
from minepilot.testing import FakeServer, T2


async def test_mcp_tool_layer(tmp_path):
    with FakeServer(bridge_file=tmp_path / 'bridge.json') as fake:
        async with AsyncClient(bridge_file=fake.bridge_file) as client:
            layer = ToolLayer(client)
            assert len(await layer.list_robots()) == 2
            await layer.claim(T2)
            assert (await layer.walk(T2, .5))['vx'] == .5
            assert (await layer.get_observation(T2))['robot'] == T2
            await layer.stop(T2)
            await layer.chase(T2, [1, 0, 1])
            fake.chat(T2, '@Ada go to 1 0 1')
            await client.next_event(2)
            assert (await layer.read_chat(T2))[0]['data']['name'] == 'Steve'
            fake.fall(T2)
            assert (await layer.recover(T2))['accepted']


async def test_official_mcp_registered_tools_and_dispatch(tmp_path):
    with FakeServer(bridge_file=tmp_path / 'bridge.json') as fake:
        async with AsyncClient(bridge_file=fake.bridge_file) as client:
            app = create_server(client)
            tools = await app.list_tools()
            assert {t.name for t in tools} == {'list_robots', 'claim', 'walk', 'stop', 'recover', 'chase', 'get_observation', 'read_chat'}
            result = await app.call_tool('list_robots', {})
            assert 't2' in str(result)
            result = await app.call_tool('claim', {'robot': T2})
            assert 'agent' in str(result)
            result = await app.call_tool('walk', {'robot': T2, 'vx': .5})
            assert '0.5' in str(result)
            await app.call_tool('stop', {'robot': T2})


async def test_read_tools_can_connect_first_concurrently(tmp_path):
    with FakeServer(bridge_file=tmp_path / 'bridge.json') as fake:
        client = AsyncClient(bridge_file=fake.bridge_file)
        layer = ToolLayer(client)
        try:
            robots, observation, chat = await asyncio.gather(layer.list_robots(), layer.get_observation(T2), layer.read_chat())
            assert len(robots) == 2 and observation['robot'] == T2 and chat == []
        finally:
            await client.close()


async def test_official_stdio_session(tmp_path):
    import sys
    from mcp import ClientSession, StdioServerParameters
    from mcp.client.stdio import stdio_client
    with FakeServer(bridge_file=tmp_path / 'bridge.json') as fake:
        parameters = StdioServerParameters(command=sys.executable, args=['-m', 'minepilot.mcp', '--bridge-file', str(fake.bridge_file)])
        async with stdio_client(parameters) as (read, write):
            async with ClientSession(read, write) as session:
                await session.initialize()
                assert len((await session.list_tools()).tools) == 8
                assert not (await session.call_tool('get_observation', {'robot': T2})).isError
                assert not (await session.call_tool('claim', {'robot': T2})).isError
                assert not (await session.call_tool('walk', {'robot': T2, 'vx': .5})).isError
                fake.chat(T2, '@Ada stop')
                await asyncio.sleep(.05)
                chat = await session.call_tool('read_chat', {'robot': T2})
                assert 'Steve' in str(chat)
                assert not (await session.call_tool('stop', {'robot': T2})).isError
