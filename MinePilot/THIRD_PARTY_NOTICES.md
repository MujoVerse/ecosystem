# Third-party notices

MinePilot bundles **Java-WebSocket 1.6.0** (`org.java-websocket:Java-WebSocket`),
Copyright (c) 2010–2020 Nathan Rajlich, under the MIT license.
Source: https://github.com/TooTallNate/Java-WebSocket/tree/v1.6.0
The complete license is in `licenses/Java-WebSocket-MIT.txt` and in the mod jar.
Minecraft already supplies its SLF4J logging API; no additional logging implementation
or transitive dependencies are bundled.

This small library handles RFC 6455 fragmentation, masking, ping/pong, close handshakes
and Java/Python interoperability. Java 21 supplies a WebSocket **client**, not a server.
Using the maintained library avoids maintaining a second framing implementation.
The protocol, driver, SDK, fake server, examples and documentation are original work.
No MineBot source or documentation was accessed or incorporated.

The separately installed Python SDK depends on `websockets` (BSD-3-Clause).
Its optional `mcp` extra uses the official MCP Python SDK (MIT), and its optional
`numpy` extra supports recording analysis (BSD-3-Clause). These Python dependencies
are resolved by the user's package installer; they are not bundled in the mod jar.

## B-Human cyclic motion contract

The cyclic observation/action contract is independently reimplemented from B-Human code release 2026, tag coderelease2026, commit `2e3374ba896da8288607f9a1881b876642fe18b8`. Full original conditions, copyright and disclaimer are retained in `licenses/BHUMAN-2026-LICENSE.md`.

This product includes software developed by B-Human (http://www.b-human.de).
