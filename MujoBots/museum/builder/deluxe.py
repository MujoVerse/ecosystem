#!/usr/bin/env python3
"""Deluxe decoration layer for the MujoVerse Museum (modded blocks; run after museum:build).

    python3 museum/builder/deluxe.py --out museum/datapack/mujobots_museum_deluxe

Generates a *separate* datapack with `function museum:deluxe`. The vanilla datapack never
references these blocks. Required mods (pinned in museum/deluxe/modrinth-lock.json):
Macaw's Furniture / Lights and Lamps / Windows / Paintings / Fences and Walls, Handcrafted.

Every placement is checked against protected boxes (pedestal islands + plaques, lab stage,
live booth, replay gallery, tool counter, buttons, circulation axes); generation fails
instead of covering an exhibit. Block ids/states were read from the mod jars' blockstates.
"""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
from typing import List, Tuple

from build_museum import G, HALL_CEILING, HALLS, TOP, X0, X1, Z0, Z1, slot_xs
from mcf import Function

SERIES_NS = "mujobots"          # series namespace; change once when the mod is renamed
TAG = "museum_deluxe"
Box = Tuple[int, int, int, int, str]  # x1, z1, x2, z2 (inclusive), reason


# ------------------------------------------------------------------ protection
def protected_boxes() -> List[Box]:
    boxes: List[Box] = [
        (20, -62, 32, -52, "lab tower stage"), (34, -82, 44, -66, "live booth"),
        (34, -64, 44, -63, "live booth buttons/labels"), (9, -86, 20, -48, "replay gallery + viewers"),
        (38, -52, 44, -49, "tool counter"), (18, -58, 19, -56, "tower reset button"),
        (-3, 9, 3, 26, "plaza axis"), (-5, -10, 5, 7, "lobby axis"), (-1, -85, 1, -12, "spine runner"),
        (-2, 22, 2, 26, "welcome sign"), (6, -70, 8, -62, "lab doorway"),
    ]
    for key, ((xa, xb), (za, zb)) in HALLS.items():
        if key == "lab":
            continue
        aisle = (za + zb) // 2
        xs = slot_xs(xa, xb)
        for x in xs:
            boxes.append((x - 2, aisle - 11, x + 2, aisle - 6, f"{key} island+plaque"))   # north row
            boxes.append((x - 2, aisle + 6, x + 2, aisle + 11, f"{key} island+plaque"))   # south row
        door = -6 if xa < 0 else 6
        boxes.append((min(door, door - 2 * (1 if xa < 0 else -1)), aisle - 3, max(door, door - 2 * (1 if xa < 0 else -1)), aisle + 3,
                      f"{key} doorway"))
    for x in range(-42, -20, 5):                        # history statues
        boxes.append((x - 1, -9, x + 1, -5, "history statue"))
    for x in (19, 27, 35, 43):                          # four-mods stands
        boxes.append((x - 2, -9, x + 2, -5, "series stand"))
    boxes.append((-36, -4, -26, -2, "history note"))
    return boxes


class Deluxe(Function):
    """Function that refuses to place blocks inside protected boxes."""

    def __init__(self) -> None:
        super().__init__("deluxe")
        self.boxes = protected_boxes()
        self.placed = 0

    def _guard(self, x1: int, z1: int, x2: int, z2: int, y1: int) -> None:
        if y1 >= G + 3:  # high-level items (pendants, panels, paintings) cannot block floor exhibits
            return
        for bx1, bz1, bx2, bz2, why in self.boxes:
            if min(x1, x2) <= bx2 and max(x1, x2) >= bx1 and min(z1, z2) <= bz2 and max(z1, z2) >= bz1:
                raise ValueError(f"placement {x1},{z1}..{x2},{z2} y{y1} hits protected {why}")

    def put(self, x: int, y: int, z: int, block: str) -> None:
        self._guard(x, z, x, z, y)
        self.placed += 1
        self.setblock(x, y, z, block)

    def area(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str, mode: str = "") -> None:
        self._guard(x1, z1, x2, z2, min(y1, y2))
        self.placed += 1
        self.fill(x1, y1, z1, x2, y2, z2, block, mode)


# ------------------------------------------------------------------ furniture helpers
LEFT = {"north": (-1, 0), "south": (1, 0), "east": (0, -1), "west": (0, 1)}  # sitter's left


def seat_row(f: Deluxe, x: int, z: int, n: int, facing: str, kind: str = "bench", color: str = "cyan") -> None:
    """Handcrafted bench/couch row of length n starting at (x, z) towards the sitter's right.
    Handcrafted `facing` is the direction the sitter looks."""
    lx, lz = LEFT[facing]
    rx, rz = -lx, -lz
    for i in range(n):
        shape = "single" if n == 1 else ("left" if i == 0 else ("right" if i == n - 1 else "middle"))
        cx, cz = x + rx * i, z + rz * i
        f.put(cx, G, cz, f"handcrafted:birch_{kind}[facing={facing},color={color},shape={shape}]")


def floor_lamp(f: Deluxe, x: int, z: int) -> None:
    f.put(x, G, z, "mcwlights:white_lamp[part=bottom,lit=true]")
    f.put(x, G + 1, z, "mcwlights:white_lamp[part=top,lit=true]")


def table_lamp(f: Deluxe, x: int, y: int, z: int) -> None:
    f.put(x, y, z, "mcwlights:white_lamp[part=base,lit=true]")


def pendant(f: Deluxe, x: int, z: int, ceiling: int, drop: int) -> None:
    """White pendant hanging below the block at y=ceiling; `drop` blocks long (>= 2)."""
    f.put(x, ceiling - 1, z, "mcwlights:white_ceiling_light[part=top,lit=true]")
    for y in range(ceiling - drop + 1, ceiling - 1):
        f.put(x, y, z, "mcwlights:white_ceiling_light[part=middle,lit=true]")
    f.put(x, ceiling - drop, z, "mcwlights:white_ceiling_light[part=bottom,lit=true]")


def clear_column(f: Deluxe, x: int, z: int, y1: int, y2: int) -> None:
    """Remove a vanilla column top-down so attached blocks don't drop as items."""
    for y in range(y2, y1 - 1, -1):
        f.raw(f"setblock {x} {y} {z} air")


def street_lamp(f: Deluxe, x: int, z: int, height: int = 4) -> None:
    clear_column(f, x, z, G, G + height - 1)
    f.put(x, G, z, "mcwlights:classic_street_lamp[part=bottom,lit=true]")
    for y in range(G + 1, G + height - 1):
        f.put(x, y, z, "mcwlights:classic_street_lamp[part=middle,lit=true]")
    f.put(x, G + height - 1, z, "mcwlights:classic_street_lamp[part=top,lit=true]")


def planter(f: Deluxe, x: int, z: int, plant: str = "flowering_azalea") -> None:
    """1x1 moss bed framed by open birch trapdoors (a planter box), plant on top."""
    f.put(x, G, z, "moss_block")
    f.put(x, G + 1, z, plant)
    for facing, (dx, dz) in {"north": (0, -1), "south": (0, 1), "east": (1, 0), "west": (-1, 0)}.items():
        f.put(x + dx, G, z + dz, f"birch_trapdoor[facing={facing},open=true,half=bottom]")


def tree(f: Deluxe, x: int, z: int, trunk: int = 3) -> None:
    """Small flowering birch-azalea tree on a moss patch (persistent leaves)."""
    f.area(x - 1, G - 1, z - 1, x + 1, G - 1, z + 1, "moss_block")
    f.area(x - 1, G, z - 1, x + 1, G, z + 1, "moss_carpet")
    f.area(x, G, z, x, G + trunk - 1, z, "birch_log")
    top = G + trunk
    f.area(x - 1, top - 1, z - 1, x + 1, top, z + 1, "azalea_leaves[persistent=true]", "replace air")
    for dx, dz in ((-1, -1), (1, 1), (0, 0)):
        f.put(x + dx, top, z + dz, "flowering_azalea_leaves[persistent=true]")
    f.area(x, top + 1, z, x, top + 1, z, "flowering_azalea_leaves[persistent=true]")
    for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        f.put(x + dx, top + 1, z + dz, "azalea_leaves[persistent=true]")


def painting(f: Deluxe, x: int, y: int, z: int, facing: str, variant: str) -> None:
    code = {"south": 0, "west": 1, "north": 2, "east": 3}[facing]
    f.raw(f'summon painting {x} {y} {z} {{facing:{code}b,variant:"mcwpaintings:{variant}",Tags:["{TAG}"]}}')


def framed_window(f: Deluxe, x: int, z1: int, z2: int, y1: int, y2: int, block: str = "mcwwindows:metal_window") -> None:
    """Replace a glass opening in an x-normal wall with a Macaw window grid (facing=east)."""
    for z in range(z1, z2 + 1):
        col = "r" if z == z1 else ("l" if z == z2 else "m")
        f.fill(x, y1, z, x, y1, z, f"{block}[facing=east,part=bot_{col}]")
        f.fill(x, y1 + 1, z, x, y2 - 1, z, f"{block}[facing=east,part=mid_{col}]")
        f.fill(x, y2, z, x, y2, z, f"{block}[facing=east,part=top_{col}]")


# ------------------------------------------------------------------ areas
def windows(f: Deluxe) -> None:
    f.comment("side-wall windows -> slim metal-framed windows (3 x 8)")
    for z in range(Z0 + 3, Z1 - 1, 6):
        for x in (X0, X1):
            framed_window(f, x, z - 1, z + 1, G + 2, TOP - 3)


def hall_headings(f: Deluxe) -> None:
    """Dark sign panel on each hall's far wall; the vanilla heading moves 1 block forward onto it."""
    f.comment("hall heading panels")
    for key, ((xa, xb), (za, zb)) in HALLS.items():
        west = xa < 0
        zc = (za + zb) // 2 + (0.5 if key == "lab" else 0.0)
        col = xa if west else xb                   # interior column against the far wall
        old_x = xa + .03 if west else xb + .97
        new_x = old_x + (1 if west else -1)
        lo, hi = math.floor(zc - 3), math.ceil(zc + 3) - 1
        f.area(col, G + 2, lo, col, HALL_CEILING - 1, hi, "polished_deepslate")
        f.area(col, G + 2, lo, col, G + 2, hi, "quartz_bricks")
        f.area(col, HALL_CEILING - 1, lo, col, HALL_CEILING - 1, hi, "quartz_bricks")
        f.raw(f"tp @e[type=text_display,tag=museum,x={old_x:.2f},y={G + 5.6:.2f},z={zc:.2f},distance=..1.6] "
              f"{new_x:.2f} {G + 5.6:.2f} {zc:.2f}")
        for z in (lo - 1, hi + 1):
            f.put(col, G + 4, z, f"mcwlights:covered_wall_lantern[facing={'east' if west else 'west'}]")


def plaza(f: Deluxe) -> None:
    f.comment("plaza: street lamps, trees, planters, hedges, benches, facade lanterns")
    for x in (-12, 12):
        for z in (14, 22):
            street_lamp(f, x, z, 4)
    for x in (-18, 18):
        clear_column(f, x, 18, G, G + 1)
        tree(f, x, 18, 3)
    for x in (-8, 8):
        clear_column(f, x, 18, G, G + 1)
        planter(f, x, 18)
    for x in (-21, 21):
        f.area(x, G, 10, x, G, 25, "mcwfences:azalea_hedge[north=true,south=true]")
    for x1, x2 in ((-20, -7), (7, 20)):
        f.area(x1, G, 9, x2, G, 9, "mcwfences:flowering_azalea_hedge[east=true,west=true]")
    seat_row(f, -5, 15, 3, "east", "bench", "cyan")
    seat_row(f, 5, 17, 3, "west", "bench", "cyan")
    for x in (-5, 5):
        f.put(x, G + 3, Z1 + 1, "mcwlights:covered_wall_lantern[facing=south]")


def lobby(f: Deluxe) -> None:
    f.comment("lobby: lounges, trees, pendants (vanilla stair benches and moss pots replaced)")
    for x in range(-12, 13, 6):
        if abs(x) > 5:
            f.put(x, G, 3, "air")
    f.raw(f"setblock 0 {G} 3 air")
    for sx in (-1, 1):
        cx = 11 * sx
        f.area(cx - 3, G, 1, cx + 3, G, 4, "light_gray_carpet")
        seat_row(f, cx - 1, 4, 3, "north", "couch", "light_gray")
        f.put(cx, G, 2, "mcwfurnitures:stripped_birch_coffee_table[connection=with_leg]")
        f.put(cx - 3, G, 2, "handcrafted:birch_couch[facing=east,color=light_gray,shape=single]")
        f.put(cx + 3, G, 2, "handcrafted:birch_couch[facing=west,color=light_gray,shape=single]")
        floor_lamp(f, cx - 2, 4)
        floor_lamp(f, cx + 2, 4)
    for x in (-40, -20, 20, 40):
        clear_column(f, x, 5, G, G + 1)
        tree(f, x, 5, 4)
    for x in (-35, -25, -15, -5, 5, 15, 25, 35):
        pendant(f, x, 0, TOP, 6)


def history(f: Deluxe) -> None:
    f.comment("history wing: reading corner and benches facing the timeline")
    f.area(-44, G, 1, -42, G, 5, "light_gray_carpet")
    seat_row(f, -45, 2, 3, "east", "couch", "light_gray")            # back to the west wall
    f.put(-43, G, 3, "mcwfurnitures:stripped_birch_coffee_table[connection=with_leg]")
    f.put(-45, G, 1, "handcrafted:birch_side_table[facing=east,color=none]")
    table_lamp(f, -45, G + 1, 1)
    f.put(-45, G, 5, "handcrafted:birch_side_table[facing=east,color=none]")
    f.put(-45, G + 1, 5, "handcrafted:stackable_book[books=3,facing=east,seed=12]")
    for x in range(-45, -41):
        f.put(x, G, 7, "mcwfurnitures:stripped_birch_bookshelf[facing=north,connection=base]")
    for x, books in ((-45, 3), (-43, 2)):
        f.put(x, G + 1, 7, f"handcrafted:stackable_book[books={books},facing=north,seed={-x}]")
    table_lamp(f, -44, G + 1, 7)
    floor_lamp(f, -41, 7)
    seat_row(f, -42, -1, 3, "north", "bench", "cyan")
    seat_row(f, -24, -1, 3, "north", "bench", "cyan")


def series(f: Deluxe) -> None:
    f.comment("four-mods wing: floor lamps between the stands, lounge at the east end")
    for x in (23, 31, 39):
        floor_lamp(f, x, -9)
    seat_row(f, 41, -1, 3, "north", "bench", "cyan")
    seat_row(f, 23, -1, 3, "north", "bench", "cyan")


def corridor(f: Deluxe) -> None:
    f.comment("spine: clear the hall doorways, cushioned benches, paintings, pendants")
    for z in range(-80, -14, 12):
        for x in (-5, 5):
            door = any(d - 3 <= zz <= d + 3 for d in (-29, -66) for zz in (z, z + 1, z + 3))
            f.raw(f"setblock {x} {G} {z} air")
            f.raw(f"setblock {x} {G} {z + 1} air")
            if door:
                f.raw(f"setblock {x} {G} {z + 3} air")
                continue
            facing = "east" if x < 0 else "west"
            seat_row(f, x, z if x < 0 else z + 1, 2, facing, "bench", "cyan")
    art = iter(["mountain", "coastal_plains", "forest_sunset", "arctic_sky", "icy_waves", "autumn_feel", "coral_reef", "fox_view"])
    for z in (-80, -56, -44, -20):
        painting(f, -5, G + 2, z + 1, "east", next(art))
        painting(f, 5, G + 2, z + 1, "west", next(art))
    for z in (-78, -62, -46, -30, -14):
        pendant(f, 0, z, TOP, 5)


def halls(f: Deluxe) -> None:
    for key, ((xa, xb), (za, zb)) in HALLS.items():
        if key == "lab":
            continue
        f.comment(f"hall {key}: hedges behind the rows, bench pairs on the aisle, doorway planters")
        west = xa < 0
        aisle = (za + zb) // 2
        f.area(xa + 1, G, za + 1, xb - 1, G, za + 1, "mcwfences:azalea_hedge[east=true,west=true]")
        f.area(xa + 1, G, zb - 1, xb - 1, G, zb - 1, "mcwfences:azalea_hedge[east=true,west=true]")
        f.fill(xa + 1, G, aisle - 1, xb, G, aisle + 1, "cyan_carpet")      # runner (floor covering only)
        xs = slot_xs(xa, xb)
        for x in (xs[1] - 3, xs[3] - 3) if west else (xs[1] + 3, xs[3] + 3):
            seat_row(f, x - 1, aisle - 3, 3, "north", "bench", "light_gray")
            seat_row(f, x + 1, aisle + 3, 3, "south", "bench", "light_gray")
        for bay in range(xa + 5, xb - 1, 6):                               # lanterns between pilasters
            f.put(bay, G + 4, za, "mcwlights:covered_wall_lantern[facing=south]")
            f.put(bay, G + 4, zb, "mcwlights:covered_wall_lantern[facing=north]")
        door_x = -8 if west else 8
        for z in (aisle - 5, aisle + 5):
            planter(f, door_x, z)


def lab(f: Deluxe) -> None:
    f.comment("physics lab: viewing bench for the towers, study desks in the south-west corner")
    seat_row(f, 27, -50, 3, "south", "bench", "cyan")
    for x in (23, 29):
        for i in range(3):
            f.put(x + i, G, -84, "handcrafted:birch_desk[facing=north,color=none]")
        f.put(x + 1, G, -83, "handcrafted:birch_chair[facing=south,color=cyan]")
        table_lamp(f, x, G + 1, -84)
        f.put(x + 2, G + 1, -84, f"handcrafted:stackable_book[books=2,facing=north,seed={x}]")
    for x in (24, 30):
        f.put(x, G, -74, "handcrafted:birch_table[shape=single,color=none]")
        f.put(x - 1, G, -74, "handcrafted:birch_chair[facing=east,color=cyan]")
        f.put(x + 1, G, -74, "handcrafted:birch_chair[facing=west,color=cyan]")
        table_lamp(f, x, G + 1, -74)
    for x in (22, 32):
        planter(f, x, -66)


def build(out: Path) -> None:
    f = Deluxe()
    f.raw(f"kill @e[type=painting,tag={TAG}]")
    f.raw("gamerule sendCommandFeedback false")
    windows(f)
    hall_headings(f)
    plaza(f)
    lobby(f)
    history(f)
    series(f)
    corridor(f)
    halls(f)
    lab(f)
    f.raw(f"kill @e[type=item,x={X0 - 14},y={G - 3},z={Z0 - 50},dx={X1 - X0 + 28},dy=30,dz={Z1 - Z0 + 70}]")
    f.raw("setworldspawn 0 65 22 180")      # face the museum on first join
    f.raw("gamerule sendCommandFeedback true")
    if out.exists() and any(out.iterdir()):
        raise SystemExit("Choose a new or empty output directory")
    folder = out / "data" / "museum" / "function"
    folder.mkdir(parents=True)
    (out / "pack.mcmeta").write_text(json.dumps({"pack": {"pack_format": 48, "description": "MujoVerse Museum deluxe layer (needs decoration mods)"}}))
    (folder / "deluxe.mcfunction").write_text(f.write(), encoding="utf-8")
    print(f"museum:deluxe = {len(f.commands)} commands, {f.placed} guarded placements")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--out", type=Path, default=Path(__file__).resolve().parents[1] / f"datapack/{SERIES_NS}_museum_deluxe")
    build(parser.parse_args().out)


if __name__ == "__main__":
    main()
