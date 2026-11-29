#!/usr/bin/env python3
"""Generate the MujoVerse Museum datapack (vanilla blocks + MujoBots/MujoCraft commands).

    python3 museum/builder/build_museum.py --exhibits packs/exhibits/assets/mujobots/exhibits \
        --out museum/datapack/mujobots_museum

In a fresh superflat world (ground surface y=65) run `/function museum:build`.
Layout (x east, z south, entrance on the south):
  plaza z 9..24 | lobby z -10..7: history (west), title (centre), four mods (east)
  spine corridor x -5..5 | humanoids (NW of lobby) | legged & aerial (NE)
  manipulation (far west) | MujoCraft physics lab (far east)
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Dict, List, Tuple

from mcf import Function, lines

G = 65            # standing level; floor blocks at G-1
TOP = 77          # ceiling block layer
X0, X1, Z0, Z1 = -46, 46, -86, 8
TEAL, WARM, MUTED = "#3fd8c8", "#f2d7a0", "#aab4bf"

HALLS = {
    "humanoid": ((-45, -7), (-46, -12)),
    "legged": ((7, 45), (-46, -12)),
    "manipulation": ((-45, -7), (-85, -48)),
    "lab": ((7, 45), (-85, -48)),
}
CATEGORY_HALL = {"humanoid": "humanoid", "biped": "legged", "quadruped": "legged", "aerial": "legged",
                 "arm": "manipulation", "hand": "manipulation", "mobile": "manipulation", "other": "legged"}


def heading(f: Function, x: float, z: float, facing: str, zh: str, en: str, y: float = G + 6.2) -> None:
    f.text(x, y, z, lines({"text": zh, "color": "white", "bold": True}, {"text": en, "color": TEAL}),
           facing=facing, scale=2.4, width=400, background=0x00000000)


# ------------------------------------------------------------------ shell
def shell(f: Function) -> None:
    f.comment("clear and level the site")
    f.fill(X0 - 14, G, Z0 - 50, X1 + 14, G + 20, Z1 + 20, "air")
    f.fill(X0 - 14, G - 1, Z0 - 50, X1 + 14, G - 1, Z1 + 20, "grass_block")
    f.comment("floors")
    f.fill(X0, G - 1, Z0, X1, G - 1, Z1, "polished_deepslate")
    f.fill(-45, G - 1, -10, 45, G - 1, 7, "polished_diorite")
    for x in range(-44, 45, 6):  # lobby inlay lines
        f.fill(x, G - 1, -9, x, G - 1, 6, "smooth_quartz")
    f.fill(-45, G - 1, -1, 45, G - 1, -1, "cyan_terracotta")
    f.fill(-5, G - 1, -85, 5, G - 1, -11, "smooth_stone")
    f.fill(0, G - 1, -85, 0, G - 1, -11, "cyan_terracotta")
    f.comment("outer walls")
    f.box(X0, G, Z0, X1, TOP - 1, Z1, "white_concrete")
    f.box(X0, G, Z0, X1, G, Z1, "deepslate_tiles")
    f.box(X0, TOP - 1, Z0, X1, TOP - 1, Z1, "quartz_bricks")
    for x in range(X0, X1 + 1, 6):
        f.fill(x, G, Z0, x, TOP - 1, Z0, "quartz_pillar")
        f.fill(x, G, Z1, x, TOP - 1, Z1, "quartz_pillar")
    for z in range(Z0, Z1 + 1, 6):
        f.fill(X0, G, z, X0, TOP - 1, z, "quartz_pillar")
        f.fill(X1, G, z, X1, TOP - 1, z, "quartz_pillar")
    f.comment("tall windows on the side walls")
    for z in range(Z0 + 3, Z1 - 1, 6):
        for x in (X0, X1):
            f.fill(x, G + 2, z - 1, x, TOP - 3, z + 1, "light_gray_stained_glass")
    f.comment("roof with skylights")
    f.fill(X0, TOP, Z0, X1, TOP, Z1, "smooth_quartz")
    for x in range(-40, 41, 10):
        f.fill(x - 1, TOP, -84, x + 1, TOP, 6, "light_gray_stained_glass")
    f.fill(X0, TOP + 1, Z0, X1, TOP + 1, Z1, "smooth_quartz_slab")
    for x in range(-40, 41, 10):
        f.fill(x - 1, TOP + 1, -84, x + 1, TOP + 1, 6, "air")
    f.comment("interior partitions")
    wall = "white_concrete"
    f.fill(-45, G, -11, 45, TOP - 1, -11, wall)           # lobby / halls
    f.fill(-6, G, -85, -6, TOP - 1, -12, wall)             # spine west
    f.fill(6, G, -85, 6, TOP - 1, -12, wall)               # spine east
    f.fill(-45, G, -47, -7, TOP - 1, -47, wall)            # humanoid / manipulation
    f.fill(7, G, -47, 45, TOP - 1, -47, wall)              # legged / lab
    for x1, x2, z1, z2 in ((-45, 45, -11, -11), (-6, -6, -85, -12), (6, 6, -85, -12), (-45, -7, -47, -47), (7, 45, -47, -47)):
        f.fill(x1, G, z1, x2, G, z2, "deepslate_tiles")
        f.fill(x1, TOP - 1, z1, x2, TOP - 1, z2, "quartz_bricks")
    f.comment("openings")
    f.fill(-4, G, -11, 4, G + 6, -11, "air")               # lobby -> spine
    for z in (-29, -66):
        f.fill(-6, G, z - 3, -6, G + 5, z + 3, "air")
        f.fill(6, G, z - 3, 6, G + 5, z + 3, "air")
        for x in (-6, 6):
            f.fill(x, G + 6, z - 3, x, G + 6, z + 3, "smooth_quartz_stairs[half=top]")
    f.fill(-3, G, Z1, 3, G + 6, Z1, "air")                 # entrance
    f.comment("hidden ceiling lights")
    for x in range(-43, 44, 5):
        for z in range(-83, 7, 5):
            f.setblock(x, TOP - 2, z, "light[level=15]")
    for x in range(-40, 41, 10):  # lit ceiling bands under skylights at night
        for z in range(-82, 6, 8):
            f.setblock(x, TOP - 1, z, "ochre_froglight")


def decorate(f: Function) -> None:
    """Interior rhythm: pilasters, accent band, wainscot, runners, benches, plants."""
    f.comment("interior decoration")
    walls = [  # (x1, z1, x2, z2, face) interior wall faces of each room
        (-45, -12, -7, -12, "south"), (7, -12, 45, -12, "south"), (-45, -46, -7, -46, "north"), (7, -46, 45, -46, "north"),
        (-45, -48, -7, -48, "south"), (7, -48, 45, -48, "south"), (-45, -85, -7, -85, "north"), (7, -85, 45, -85, "north"),
    ]
    for x1, z1, x2, z2, face in walls:
        f.fill(x1, G + 1, z1, x2, G + 1, z2, "stripped_birch_log[axis=x]")
        f.fill(x1, G + 2, z1, x2, G + 2, z2, "birch_slab[type=bottom]")
        f.fill(x1, G + 6, z1, x2, G + 6, z2, "cyan_terracotta")
        for x in range(x1 + 2, x2, 6):
            f.fill(x, G + 1, z1, x, G + 7, z1, "quartz_pillar")
    for x in (-45, 45):  # spine-facing hall end walls get the band too
        for z1, z2 in ((-45, -13), (-84, -49)):
            f.fill(x, G + 6, z1, x, G + 6, z2, "cyan_terracotta")
    f.comment("corridor: runner, benches, plants")
    f.fill(-1, G - 1, -84, 1, G - 1, -12, "gray_glazed_terracotta")
    f.fill(0, G - 1, -84, 0, G - 1, -12, "cyan_terracotta")
    for z in range(-80, -14, 12):
        for x in (-5, 5):
            f.setblock(x, G, z, f"birch_stairs[facing={'east' if x < 0 else 'west'}]")
            f.setblock(x, G, z + 1, f"birch_stairs[facing={'east' if x < 0 else 'west'}]")
            f.setblock(x, G, z + 3, "potted_azalea_bush")
    f.comment("lobby plants and benches")
    for x in (-40, -20, 20, 40):
        f.setblock(x, G, 5, "moss_block"); f.setblock(x, G + 1, 5, "azalea")
    for x in range(-12, 13, 6):
        f.setblock(x, G, 3, "smooth_quartz_stairs[facing=north]")


HALL_CEILING = G + 8


def dropped_ceilings(f: Function) -> None:
    """Exhibit halls get an 8-high ceiling with a light grid; the lobby and spine stay tall."""
    for (xa, xb), (za, zb) in HALLS.values():
        f.fill(xa, HALL_CEILING, za, xb, HALL_CEILING, zb, "smooth_quartz")
        for x in range(xa + 2, xb, 6):
            f.fill(x, HALL_CEILING, za + 1, x, HALL_CEILING, zb - 1, "pearlescent_froglight")
        for x in range(xa + 3, xb, 5):  # invisible fill light so halls read well with shader packs
            for z in range(za + 3, zb, 5):
                f.setblock(x, G + 4, z, "light[level=13]")
        f.fill(xa, HALL_CEILING - 1, za, xb, HALL_CEILING - 1, za, "quartz_bricks")
        f.fill(xa, HALL_CEILING - 1, zb, xb, HALL_CEILING - 1, zb, "quartz_bricks")


def spotlight(f: Function, x: int, z: int) -> None:
    """Short pendant above a pedestal, hanging from the dropped ceiling."""
    f.setblock(x, HALL_CEILING - 1, z, "chain")
    f.setblock(x, HALL_CEILING - 2, z, "end_rod[facing=down]")
    f.setblock(x, HALL_CEILING - 3, z, "light[level=12]")


def plaza(f: Function) -> None:
    f.comment("entrance plaza")
    f.fill(-20, G - 1, 9, 20, G - 1, 26, "polished_andesite")
    f.fill(-3, G - 1, 9, 3, G - 1, 26, "smooth_stone")
    f.fill(0, G - 1, 9, 0, G - 1, 26, "cyan_terracotta")
    for x in (-12, 12):
        for z in (14, 22):
            f.setblock(x, G, z, "polished_deepslate_wall")
            f.setblock(x, G + 1, z, "polished_deepslate_wall")
            f.setblock(x, G + 2, z, "lantern")
    for x in (-18, -8, 8, 18):
        f.setblock(x, G, 18, "moss_block")
        f.setblock(x, G + 1, 18, "flowering_azalea")
    f.text(0, G + 8.6, Z1 + 1.03, lines({"text": "MujoVerse 机器人博物馆", "color": "white", "bold": True},
                                       {"text": "MUJOVERSE MUSEUM OF ROBOTS", "color": TEAL}),
           facing="south", scale=3.2, width=600, background=0x00000000)
    f.text(0, G + 1.8, 24.5, lines({"text": "欢迎参观", "color": "white", "bold": True},
                                   {"text": "MujoCraft · MujoBots · MinePilot · MineArena", "color": MUTED}),
           facing="south", scale=1.2, width=300)


# ------------------------------------------------------------------ lobby
def lobby(f: Function) -> None:
    f.comment("lobby centre: title wall facing the entrance")
    f.fill(-12, G, -10, 12, G + 9, -10, "polished_deepslate")
    f.fill(-12, G + 10, -10, 12, G + 10, -10, "cyan_terracotta")
    f.fill(-5, G, -10, 5, G + 6, -10, "air")  # keep the spine opening visible
    heading(f, 0, -8.97, "south", "从仿真到身体", "FROM SIMULATION TO EMBODIMENT", y=G + 7.4)
    f.text(-8.5, G + 3.4, -8.97, lines(
        {"text": "这座博物馆里的每一台机器人", "color": "white"},
        {"text": "都来自真实的机器人模型文件（MJCF）", "color": "white"},
        {"text": "可动的机器人由 MuJoCo 物理引擎驱动", "color": MUTED},
        {"text": "看向展品即可查看详细信息", "color": TEAL}), facing="south", scale=.9, width=220)
    f.text(8.5, G + 3.4, -8.97, lines(
        {"text": "路线 · Route", "color": TEAL, "bold": True},
        {"text": "← 机器人简史 · History", "color": "white"},
        {"text": "↑ 人形 / 足式 / 操作 / 物理实验室", "color": "white"},
        {"text": "→ 四个模组 · The Series", "color": "white"}), facing="south", scale=.9, width=220)


def history_wing(f: Function, statues: bool = True) -> None:
    f.comment("history wing (west lobby)")
    heading(f, -31, -9.97, "south", "机器人简史", "A SHORT HISTORY OF ROBOTS")
    timeline = [
        (-42, "1961", "Unimate", "第一台工业机器人投入产线"),
        (-37, "1966", "Shakey", "首个能感知并规划行动的移动机器人"),
        (-32, "1973", "WABOT-1", "早稻田大学的全尺寸人形机器人"),
        (-27, "2000", "ASIMO", "本田的双足人形机器人"),
        (-22, "2005", "BigDog", "液压驱动的四足机器人"),
    ]
    f.fill(-45, G + 2, -10, -18, G + 2, -10, "cyan_terracotta")
    for x, year, name, line in timeline:
        f.fill(x - 1, G, -8, x + 1, G, -6, "smooth_quartz")
        f.text(x, G + 3.1, -9.97, lines({"text": year, "color": TEAL, "bold": True}, {"text": name, "color": "white", "bold": True},
                                         {"text": line, "color": MUTED}), facing="south", scale=.75, width=120)
        if statues:
            STATUES[name](f, x + .0, G + 1.0, -7.0)
    f.text(-31, G + 1.4, -2.6, lines({"text": "这些早期机器人没有公开模型，以方块雕塑表示", "color": MUTED},
                                     {"text": "Statues: no public models exist for these robots", "color": "#7f8a96"}),
           facing="north", scale=.7, width=300)


def _parts(f: Function, x: float, y: float, z: float, parts: List[Tuple[str, float, float, float, float, float, float]],
           k: float = 1.6) -> None:
    for block, dx, dy, dz, sx, sy, sz in parts:
        sx, sy, sz, dx, dy, dz = sx * k, sy * k, sz * k, dx * k, dy * k, dz * k
        f.block_display(x + .5 + dx - sx / 2, y + dy, z + .5 + dz - sz / 2, block, sx, sy, sz)


STATUES = {
    "Unimate": lambda f, x, y, z: _parts(f, x, y, z, [
        ("gray_concrete", 0, 0, 0, .9, .6, .9), ("iron_block", 0, .6, 0, .5, .7, .5),
        ("light_gray_concrete", .35, 1.15, 0, 1.2, .25, .3), ("black_concrete", .95, 1.0, 0, .15, .35, .3)]),
    "Shakey": lambda f, x, y, z: _parts(f, x, y, z, [
        ("black_concrete", 0, 0, 0, .9, .25, .7), ("light_gray_concrete", 0, .25, 0, .8, .6, .6),
        ("gray_concrete", 0, .85, 0, .2, .7, .2), ("black_concrete", 0, 1.55, 0, .45, .3, .35),
        ("lightning_rod", 0, 1.85, 0, .15, .5, .15)]),
    "WABOT-1": lambda f, x, y, z: _parts(f, x, y, z, [
        ("gray_concrete", -.18, 0, 0, .22, .8, .3), ("gray_concrete", .18, 0, 0, .22, .8, .3),
        ("orange_terracotta", 0, .8, 0, .7, .7, .45), ("gray_concrete", -.48, .85, 0, .16, .6, .16),
        ("gray_concrete", .48, .85, 0, .16, .6, .16), ("black_concrete", 0, 1.5, 0, .35, .3, .3)]),
    "ASIMO": lambda f, x, y, z: _parts(f, x, y, z, [
        ("white_concrete", -.14, 0, 0, .2, .65, .25), ("white_concrete", .14, 0, 0, .2, .65, .25),
        ("white_concrete", 0, .65, 0, .55, .6, .35), ("gray_concrete", 0, .95, -.25, .35, .3, .2),
        ("white_concrete", -.36, .7, 0, .14, .5, .14), ("white_concrete", .36, .7, 0, .14, .5, .14),
        ("white_concrete", 0, 1.25, 0, .4, .38, .38), ("black_stained_glass", 0, 1.3, .17, .3, .2, .06)]),
    "BigDog": lambda f, x, y, z: _parts(f, x, y, z, [
        ("green_terracotta", 0, .6, 0, 1.1, .35, .45), ("gray_concrete", -.42, 0, -.15, .12, .6, .12),
        ("gray_concrete", -.42, 0, .15, .12, .6, .12), ("gray_concrete", .42, 0, -.15, .12, .6, .12),
        ("gray_concrete", .42, 0, .15, .12, .6, .12), ("black_concrete", .62, .65, 0, .15, .25, .3)]),
}


def series_wing(f: Function) -> None:
    f.comment("four mods wing (east lobby)")
    heading(f, 31, -9.97, "south", "四个模组", "THE MUJOBOTS SERIES")
    mods = [
        (19, "MujoCraft", "MuJoCo 物理引擎接入 Minecraft", ["方块刚体化 · 物理重锤", "与瓦尔基里天空联动"], "mujocraft:physics_hammer"),
        (27, "MujoBots", "真实机器人模型与学习型控制器", ["G1 / Go1 实时物理", "34 款机器人图鉴"], "mujobots:robot_capsule"),
        (35, "MinePilot", "第一人称驾驶机器人", ["WASD 操控 · 头部视角", "地面点选导航"], "mujobots:robot_remote"),
        (43, "MineArena", "RoboCup 规则的机器人足球", ["官方 GameController", "1v1 到 5v5"], "minearena:arena_capsule"),
    ]
    for x, name, line, features, item in mods:
        f.fill(x - 2, G - 1, -9, x + 2, G - 1, -5, "smooth_quartz")
        f.fill(x - 1, G, -9, x + 1, G + 3, -9, "polished_deepslate")
        f.raw(f"summon item_frame {x} {G + 2} -8 {{Facing:3b,Fixed:1b,Invisible:1b,Tags:[\"museum\"],Item:{{id:\"{item}\",count:1}}}}")
        f.text(x, G + 4.4, -7.97, lines({"text": name, "color": "white", "bold": True}, {"text": line, "color": TEAL},
                                        *({"text": feat, "color": MUTED} for feat in features)),
               facing="south", scale=.85, width=170)


# ------------------------------------------------------------------ exhibit halls
def robots(exhibits: Path) -> List[dict]:
    index = json.loads((exhibits / "index.json").read_text(encoding="utf-8"))
    return [json.loads((exhibits / row["id"] / "robot.json").read_text(encoding="utf-8")) for row in index["robots"]]


def pedestal_island(f: Function, x: int, z: int, size: int = 3, height: int = 1) -> None:
    r = size // 2
    f.fill(x - r - 1, G - 1, z - r - 1, x + r + 1, G - 1, z + r + 1, "smooth_quartz")
    f.fill(x - r, G, z - r, x + r, G + height - 1, z + r, "mujobots:robot_pedestal")


def plaque(f: Function, robot: dict, x: float, z: float, facing: str, scale: float = 1.0) -> None:
    year = f" · {robot['year']}" if robot.get("year") else ""
    enlarged = f" · 放大 ×{scale:g}" if scale != 1 else ""
    f.text(x, G + .15, z, lines({"translate": f"exhibit.mujobots.{robot['id']}", "color": "white", "bold": True},
                                {"text": f"{robot['maker']}{year}", "color": MUTED},
                                {"text": f"{robot['dof']} DoF · {robot['heightMetres']:.2f} m{enlarged}", "color": TEAL}),
           facing=facing, scale=.55, width=160)


SLOT_STEP = 5  # 3x3 pedestal + 1-block quartz rim: neighbouring rims touch, 2 rows of 7 per hall


def slot_xs(xa: int, xb: int) -> List[int]:
    """Pedestal centre x positions along a hall, from the spine outwards (shared with deluxe.py)."""
    return list(range(xb - 4, xa + 2, -SLOT_STEP)) if xa < 0 else list(range(xa + 4, xb - 2, SLOT_STEP))


def hall(f: Function, key: str, members: List[dict], zh: str, en: str) -> None:
    (xa, xb), (za, zb) = HALLS[key]
    f.comment(f"hall {key}: {len(members)} robots")
    aisle = (za + zb) // 2
    # heading on the hall's far wall (opposite the spine), facing the spine
    far_x = xa + .03 if xa < 0 else xb + .97
    f.text(far_x, G + 5.6, aisle, lines({"text": zh, "color": "white", "bold": True}, {"text": en, "color": TEAL}),
           facing="east" if xa < 0 else "west", scale=2.2, width=400, background=0x00000000)
    f.fill(xa, G - 1, aisle - 1, xb, G - 1, aisle + 1, "smooth_stone")
    slots = []
    xs = slot_xs(xa, xb)
    for row_z, facing in ((aisle - 9, "south"), (aisle + 9, "north")):
        for x in xs:
            slots.append((x, row_z, facing))
    for robot, (x, z, facing) in zip(members, slots):
        tall = robot["category"] in ("hand",) or robot["heightMetres"] < .35
        height = 2 if tall else 1
        pedestal_island(f, x, z, 3, height)
        spotlight(f, x, z)
        lift = 0
        if robot["category"] == "aerial":
            lift = 1.6
            f.fill(x, G + height, z, x, G + height, z, "chain")
        clip = "dance" if "dance" in robot["clips"] else ("sweep" if "sweep" in robot["clips"] else None)
        scale = 1.0
        if robot["heightMetres"] < .25:  # palm-sized robots are shown enlarged; the plaque says so
            scale = float(min(10, round(.5 / max(robot["heightMetres"], .01))))
        f.exhibit(robot["id"], x + .5, G + height + lift, z + .5, facing, clip or ("pose" if scale != 1 else None), scale)
        plaque(f, robot, x + .5, z + (2.62 if facing == "south" else -1.62), facing, scale)
    if len(members) > len(slots):
        f.comment(f"WARNING: {len(members) - len(slots)} robots did not fit in hall {key}")


def lab(f: Function) -> None:
    (xa, xb), (za, zb) = HALLS["lab"]
    f.comment("MujoCraft physics lab")
    f.text(xb + .97, G + 5.6, (za + zb) // 2 + .5, lines({"text": "MujoCraft 物理实验室", "color": "white", "bold": True},
                                                    {"text": "PHYSICS LAB", "color": TEAL}),
           facing="west", scale=2.2, width=400, background=0x00000000)
    # tool counter: buttons on the floor powering command blocks below it
    for i, (item, zh) in enumerate((("mujocraft:physics_hammer", "领取物理重锤"), ("mujocraft:assembly_wand", "领取刚体装配杖"))):
        x, z = 39 + i * 3, -51
        f.setblock(x, G - 2, z, f'command_block{{Command:"give @p[distance=..6] {item}",auto:0b}}')
        f.setblock(x, G - 1, z, "polished_deepslate")
        f.setblock(x, G, z, "polished_blackstone_button[face=floor]")
        f.text(x + .5, G + 1.0, z - .05, {"text": zh, "color": WARM}, facing="north", scale=.6, width=120)
    f.text(42.5, G + 3.2, -47.03, lines({"text": "试试看", "color": TEAL, "bold": True},
                                       {"text": "重锤：左键敲击刚体或机器人，右键调节力度", "color": "white"},
                                       {"text": "装配杖：左右键选两个角，潜行+右键变成刚体", "color": "white"}),
           facing="north", scale=.6, width=260)
    # crate stage with a template stored underground; reset re-clones and re-assembles
    stage = (20, -62, 32, -52)
    f.fill(stage[0], G - 1, stage[1], stage[2], G - 1, stage[3], "yellow_concrete")
    f.fill(stage[0] + 1, G - 1, stage[1] + 1, stage[2] - 1, G - 1, stage[3] - 1, "smooth_stone")
    towers = [((22, -60), "oak_planks", 6), ((26, -60), "bricks", 5), ((30, -60), "spruce_planks", 4),
              ((22, -55), "stone_bricks", 3), ((26, -55), "copper_block", 4), ((30, -55), "white_concrete", 5)]
    template_y = G - 30
    f.fill(stage[0], template_y, stage[1], stage[2], template_y + 8, stage[3], "air")
    for (x, z), block, height in towers:
        f.fill(x, template_y, z, x + 1, template_y + height - 1, z + 1, block)
    clear = f"kill @e[type=mujocraft:structure,x={stage[0]},y={G},z={stage[1]},dx={stage[2] - stage[0]},dy=20,dz={stage[3] - stage[1]}]"
    reset = [clear, f"fill {stage[0] + 1} {G} {stage[1] + 1} {stage[2] - 1} {G + 10} {stage[3] - 1} air",
             f"clone {stage[0]} {template_y} {stage[1]} {stage[2]} {template_y + 8} {stage[3]} {stage[0]} {G} {stage[1]}"]
    assemble = [f"mujocraft assemble {x} {G} {z} {x + 1} {G + h - 1} {z + 1}" for (x, z), _, h in towers]
    lab_functions["reset_towers"] = reset + assemble
    f.setblock(19, G - 2, -57, 'command_block{Command:"function museum:reset_towers",auto:0b}')
    f.setblock(19, G - 1, -57, "polished_deepslate")
    f.setblock(19, G, -57, "polished_blackstone_button[face=floor]")
    f.text(19.5, G + 1.0, -56.4, {"text": "重置刚体塔", "color": WARM}, facing="south", scale=.6, width=120)
    f.raw("function museum:reset_towers")
    # live robot booth
    booth = (34, -82, 44, -66)
    f.fill(booth[0], G - 1, booth[1], booth[2], G - 1, booth[3], "smooth_stone")
    f.box(booth[0], G - 1, booth[1], booth[2], G - 1, booth[3], "cyan_terracotta")
    gx, gz, tx, tz = 37.5, -74.5, 41.5, -74.5
    kill_g1 = f"kill @e[type=mujobots:robot,nbt={{robot:'g1'}},x={booth[0]},y={G - 2},z={booth[1]},dx=10,dy=10,dz=16]"
    kill_go1 = f"kill @e[type=mujobots:robot,nbt={{robot:'unitree_go1'}},x={booth[0]},y={G - 2},z={booth[1]},dx=10,dy=10,dz=16]"
    lab_functions["live_g1"] = [kill_g1, f"mujobots spawn g1 {gx} {G} {gz} -90"]
    lab_functions["live_go1"] = [kill_go1, f"mujobots spawn unitree_go1 {tx} {G} {tz} -90"]
    lab_functions["live_walk"] = ["mujobots walk @e[type=mujobots:robot,x=34,y=63,z=-82,dx=10,dy=12,dz=16,nbt={robot:'g1'}] 0.3 0 0",
                                  "mujobots walk @e[type=mujobots:robot,x=34,y=63,z=-82,dx=10,dy=12,dz=16,nbt={robot:'unitree_go1'}] 0.35 0 0"]
    lab_functions["live_stop"] = ["mujobots stop @e[type=mujobots:robot,x=34,y=63,z=-82,dx=10,dy=12,dz=16]"]
    lab_functions["live_clear"] = [kill_g1, kill_go1]
    controls = [("live_g1", "召唤 G1"), ("live_go1", "召唤 Go1"), ("live_walk", "向前走"), ("live_stop", "停下"), ("live_clear", "收起")]
    for i, (fn, label) in enumerate(controls):
        x, z = 35 + i * 2, -64
        f.setblock(x, G - 2, z, f'command_block{{Command:"execute positioned {gx} {G} {gz} run function museum:{fn}",auto:0b}}')
        f.setblock(x, G - 1, z, "polished_deepslate")
        f.setblock(x, G, z, "polished_blackstone_button[face=floor]")
        f.text(x + .5, G + .9, z + .6, {"text": label, "color": WARM}, facing="south", scale=.5, width=80)
    f.text(39.5, G + 3.4, -63.4, lines({"text": "实时物理机器人", "color": TEAL, "bold": True},
                                       {"text": "学习型策略 + MuJoCo 物理，每一步都是真实计算", "color": "white"},
                                       {"text": "可以用重锤推它们一下 · 体验碰撞和推力", "color": MUTED}),
           facing="south", scale=.8, width=320)


lab_functions: Dict[str, List[str]] = {}
REPLAY_ONLY = {"unitree_g1_sonic"}


def replay_gallery(f: Function) -> None:
    """G1 reference (ARDY) vs executed (SONIC in MuJoCo) pairs, synced by linked pedestals."""
    f.comment("G1 replay gallery (lab, west half)")
    f.text(7.03, G + 5.6, -66.5, lines({"text": "参考 vs 执行", "color": "white", "bold": True},
                                        {"text": "REFERENCE vs PHYSICAL EXECUTION", "color": TEAL}),
           facing="east", scale=1.8, width=400, background=0x00000000)
    pairs = [
        ("wave_reference", "wave_executed", "挥手", "左：ARDY 生成的参考动作 · 右：SONIC 在 MuJoCo 中的物理执行"),
        ("squat_reference", "squat_executed", "蹲姿起立", "从深蹲开始；执行时双脚要真的撑住身体"),
        ("turn_reference", "turn_executed", "行走转向", "执行记录保留了真实的根部位移"),
        ("history196_executed", "history52_executed", "历史长度对照", "同一模型与指令：左 196 帧历史 · 右 52 帧历史"),
    ]
    for i, (left, right, zh, note) in enumerate(pairs):
        z = -82 + i * 9          # pair centre; viewers stand east (x ~ 18) looking west
        f.fill(9, G - 1, z - 4, 15, G - 1, z + 4, "smooth_quartz")
        f.fill(10, G, z - 3, 14, G, z + 3, "mujobots:robot_pedestal")
        spotlight(f, 12, z - 2)
        spotlight(f, 12, z + 2)
        f.exhibit("unitree_g1_sonic", 12.5, G + 1, z - 1.5, "east", left)   # viewer's left (north)
        f.exhibit("unitree_g1_sonic", 12.5, G + 1, z + 2.5, "east", right)  # viewer's right (south)
        # one button on the pedestal edge: its rising edge restarts the whole linked group in sync
        f.setblock(14, G + 1, z, "polished_blackstone_button[face=floor]")
        f.text(15.6, G + .25, z + .5, lines({"text": zh, "color": "white", "bold": True}, {"text": note, "color": MUTED},
                                            {"text": "按台边按钮同步重播", "color": WARM}), facing="east", scale=.55, width=260)
        f.raw(f"execute positioned 12.5 {G + 1} {z + .5} run mujobots exhibit restart @e[type=mujobots:exhibit,distance=..4]")


def build(exhibits: Path, out: Path) -> None:
    members: Dict[str, List[dict]] = {k: [] for k in HALLS}
    for robot in robots(exhibits):
        if robot["id"] in REPLAY_ONLY:
            continue
        members[CATEGORY_HALL.get(robot["category"], "legged")].append(robot)
    f = Function("build")
    f.raw(f"forceload add {X0 - 14} {Z0 - 50} {X1 + 14} {Z1 + 20}")
    f.raw("kill @e[type=text_display,tag=museum]")
    f.raw("kill @e[type=block_display,tag=museum]")
    f.raw("kill @e[type=item_frame,tag=museum]")
    f.raw(f"kill @e[type=mujobots:exhibit,x={X0},y={G - 2},z={Z0},dx={X1 - X0},dy=20,dz={Z1 - Z0}]")
    for g, v in (("doDaylightCycle", "false"), ("doWeatherCycle", "false"), ("doMobSpawning", "false"),
                 ("commandBlockOutput", "false"), ("sendCommandFeedback", "false"), ("mujobotsAutoGetUp", "true")):
        f.raw(f"gamerule {g} {v}")
    f.raw("time set 6000")
    shell(f)
    decorate(f)
    dropped_ceilings(f)
    plaza(f)
    lobby(f)
    history_wing(f)
    series_wing(f)
    hall(f, "humanoid", members["humanoid"], "人形机器人馆", "HUMANOIDS")
    hall(f, "legged", members["legged"], "足式与飞行机器人馆", "LEGGED & AERIAL")
    hall(f, "manipulation", members["manipulation"], "操作与灵巧手馆", "MANIPULATION")
    lab(f)
    replay_gallery(f)
    f.raw("setworldspawn 0 65 22")
    f.raw("gamerule sendCommandFeedback true")

    if out.exists() and any(out.iterdir()):
        raise SystemExit("Choose a new or empty output directory")
    folder = out / "data" / "museum" / "function"
    folder.mkdir(parents=True)
    (out / "pack.mcmeta").write_text(json.dumps({"pack": {"pack_format": 48, "description": "MujoVerse Museum builder"}}, ensure_ascii=False))
    (folder / "build.mcfunction").write_text(f.write(), encoding="utf-8")
    for name, commands in lab_functions.items():
        (folder / f"{name}.mcfunction").write_text("\n".join(commands) + "\n", encoding="utf-8")
    total = sum(len(m) for m in members.values())
    print(f"museum:build = {len(f.commands)} commands; {total} exhibits " +
          ", ".join(f"{k}={len(v)}" for k, v in members.items()))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--exhibits", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    build(args.exhibits, args.out)


if __name__ == "__main__":
    main()
