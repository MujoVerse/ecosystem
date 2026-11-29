"""Primitives for generating vanilla `.mcfunction` build scripts.

Coordinates are absolute block positions. Facing yaw follows Minecraft: south 0,
west 90, north 180, east -90.
"""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Iterable, List, Optional, Tuple

MAX_FILL = 32768

FACING = {"south": 0.0, "west": 90.0, "north": 180.0, "east": -90.0}


def _range(a: int, b: int) -> Tuple[int, int]:
    return (a, b) if a <= b else (b, a)


@dataclass
class Function:
    """One function file: an ordered list of commands."""

    name: str
    commands: List[str] = field(default_factory=list)

    def raw(self, command: str) -> None:
        self.commands.append(command)

    def comment(self, text: str) -> None:
        self.commands.append("# " + text)

    # ------------------------------------------------------------ blocks
    def fill(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str, mode: str = "") -> None:
        """`/fill` split into chunks under the 32768-block limit."""
        x1, x2 = _range(x1, x2)
        y1, y2 = _range(y1, y2)
        z1, z2 = _range(z1, z2)
        layer = (x2 - x1 + 1) * (y2 - y1 + 1)
        step = max(1, MAX_FILL // max(layer, 1))
        if layer > MAX_FILL:  # very wide volume: split along y as well
            for y in range(y1, y2 + 1):
                self.fill(x1, y, z1, x2, y, z2, block, mode)
            return
        z = z1
        while z <= z2:
            top = min(z2, z + step - 1)
            suffix = f" {mode}" if mode else ""
            self.commands.append(f"fill {x1} {y1} {z} {x2} {y2} {top} {block}{suffix}")
            z = top + 1

    def box(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str) -> None:
        """Hollow box walls (no floor/ceiling)."""
        self.fill(x1, y1, z1, x2, y2, z1, block)
        self.fill(x1, y1, z2, x2, y2, z2, block)
        self.fill(x1, y1, z1, x1, y2, z2, block)
        self.fill(x2, y1, z1, x2, y2, z2, block)

    def setblock(self, x: int, y: int, z: int, block: str) -> None:
        self.commands.append(f"setblock {x} {y} {z} {block}")

    # ------------------------------------------------------------ entities
    def text(self, x: float, y: float, z: float, component: object, facing: str = "south", scale: float = 1.0,
             width: int = 200, background: Optional[int] = 0x99101418, shadow: bool = True, align: str = "center",
             tag: str = "museum") -> None:
        """A fixed text_display facing `facing` (the side visitors stand on)."""
        text = json.dumps(component, ensure_ascii=False, separators=(",", ":"))
        yaw = FACING[facing]  # front of a fixed text_display faces its yaw direction
        bg = f",background:{_signed(background)}" if background is not None else ",default_background:0b,background:0"
        nbt = (f"{{Tags:[\"{tag}\"],billboard:\"fixed\",Rotation:[{yaw:.1f}f,0f],line_width:{width},"
               f"shadow:{int(shadow)}b,see_through:0b,alignment:\"{align}\"{bg},"
               f"text:'{_escape(text)}',"
               f"transformation:{{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
               f"translation:[0f,0f,0f],scale:[{scale}f,{scale}f,{scale}f]}}}}")
        self.commands.append(f"summon text_display {x:.3f} {y:.3f} {z:.3f} {nbt}")

    def block_display(self, x: float, y: float, z: float, block: str, sx: float, sy: float, sz: float,
                      yaw: float = 0.0, tag: str = "museum") -> None:
        nbt = (f"{{Tags:[\"{tag}\"],block_state:{{Name:\"{block}\"}},Rotation:[{yaw:.1f}f,0f],"
               f"transformation:{{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
               f"translation:[0f,0f,0f],scale:[{sx}f,{sy}f,{sz}f]}}}}")
        self.commands.append(f"summon block_display {x:.3f} {y:.3f} {z:.3f} {nbt}")

    def exhibit(self, robot: str, x: float, y: float, z: float, facing: str, clip: Optional[str] = None,
                scale: float = 1.0) -> None:
        """Spawn through the registry, then select the exhibit's authored playback."""
        self.commands.append(f"mujobots spawn {robot} {x:.3f} {y:.3f} {z:.3f} {FACING[facing]:.1f}")
        target = (f"@e[type=mujobots:exhibit,x={x:.3f},y={y:.3f},z={z:.3f},"
                  "distance=..0.25,sort=nearest,limit=1]")
        if scale != 1.0:
            self.commands.append(f"data merge entity {target} {{scale:{scale:.3f}f}}")
            if clip is None:
                clip = "pose"
        if clip:
            self.commands.append(f"mujobots exhibit clip {clip} {target}")

    def write(self) -> str:
        return "\n".join(self.commands) + "\n"


def _signed(argb: int) -> int:
    return argb - (1 << 32) if argb >= 1 << 31 else argb


def _escape(text: str) -> str:
    return text.replace("\\", "\\\\").replace("'", "\\'")


def lines(*parts: Iterable[object]) -> list:
    """Join text components with newlines."""
    out: list = [""]
    for index, part in enumerate(parts):
        if index:
            out.append("\n")
        out.append(part)
    return out
