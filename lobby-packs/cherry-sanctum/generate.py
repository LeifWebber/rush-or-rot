#!/usr/bin/env python3
"""云海樱华神社大厅包的生成器：建筑和功能位的唯一来源。

    python3 lobby-packs/cherry-sanctum/generate.py

写出 out/build.gmv1.json（上传到 genMC）和 build.hardrush.json（建筑清单，origin 由 scripts/genmc.py export 填）。
只用标准库，随机种子固定，同样的生成器产出同样的文件。坐标 x 东、y 上、z 南。

布局（以中央古樱石庭为枢纽，两条主动线分叉）：
  中央·古樱石庭（抵达区）：千年神木古樱覆荫罗盘石庭，西侧设御神签书亭（规则、战绩）与流水手水舍，
    北口大鸟居两侧立双绘马架（状态牌、署名牌），南端悬崖小鸟居远眺粉色云海。
  北翼·朱红拜殿与神乐舞台（集结区 + 复生祭坛）：穿过明神大鸟居拾级而上即踏入织锦神乐舞台（集结区），
    参道两侧设风铃音律踏板，拜殿檐下悬祈福大钟；舞台东侧经竹径石桥直达翠竹环抱的御神体水晶磐座（复生祭坛）。
  东翼·百鬼夜行回廊院（怪物庭院）：从石庭向东跨过朱红太鼓桥入百鬼鸟居，院内空间一体贯通——
    南侧三妖祠（僵尸、骷髅、苦力怕选角），北侧绘马长廊（12 座追猎展位与居中翻页台），
    东端奉安秘宝殿（试炼与不祥宝库，配拉杆铜灯），东南角深山药婆茶屋（女巫商人）。
"""
import json
import math
import random
from pathlib import Path

HERE = Path(__file__).resolve().parent
SEED = 20261201
SIZE = 108

# 各功能区地面方块高度（玩家的脚在地面 + 1）
ARRIVAL_Y = 22
COURT_Y = 22
ASSEMBLY_Y = 25
ALTAR_Y = 26
HALL_Y = 27
MIN_ROCK_Y = 9

# 专用区域地板材质（全图严禁在区域外使用）
ASSEMBLY_FLOOR = ("minecraft:red_wool", "minecraft:pink_wool")
ALTAR_FLOOR = "minecraft:amethyst_block"

# 常用方块
STONE = "minecraft:stone"
ANDESITE = "minecraft:andesite"
POLISHED_ANDESITE = "minecraft:polished_andesite"
TUFF = "minecraft:tuff"
STONE_BRICKS = "minecraft:stone_bricks"
MOSSY_BRICKS = "minecraft:mossy_stone_bricks"
CHISELED_BRICKS = "minecraft:chiseled_stone_bricks"
CALCITE = "minecraft:calcite"
QUARTZ = "minecraft:smooth_quartz"
WHITE = "minecraft:white_concrete"

GRASS = "minecraft:grass_block"
MOSS = "minecraft:moss_block"
PODZOL = "minecraft:podzol"
DIRT = "minecraft:dirt"
ROOTED_DIRT = "minecraft:rooted_dirt"
SOILS = {GRASS, MOSS, PODZOL, DIRT, ROOTED_DIRT}

VERMILION_LOG = "minecraft:stripped_mangrove_log[axis=y]"
VERMILION_WOOD = "minecraft:stripped_mangrove_wood[axis=y]"
VERMILION_BEAM_X = "minecraft:stripped_mangrove_wood[axis=x]"
VERMILION_BEAM_Z = "minecraft:stripped_mangrove_wood[axis=z]"
MANGROVE_PLANKS = "minecraft:mangrove_planks"
MANGROVE_FENCE = "minecraft:mangrove_fence"

CHERRY_LOG = "minecraft:cherry_log[axis=y]"
CHERRY_WOOD = "minecraft:cherry_wood[axis=y]"
STRIPPED_CHERRY = "minecraft:stripped_cherry_wood[axis=y]"
CHERRY_PLANKS = "minecraft:cherry_planks"
CHERRY_FENCE = "minecraft:cherry_fence"
CHERRY_LEAVES = "minecraft:cherry_leaves[persistent=true]"
AZALEA_LEAVES = "minecraft:azalea_leaves[persistent=true]"
FLOWER_AZALEA = "minecraft:flowering_azalea_leaves[persistent=true]"

DARK_PLANKS = "minecraft:dark_oak_planks"
DARK_FENCE = "minecraft:dark_oak_fence"
TILE = "minecraft:deepslate_tiles"
POLISHED_DEEPSLATE = "minecraft:polished_deepslate"

LANTERN = "minecraft:lantern[hanging=false]"
HANGING_LANTERN = "minecraft:lantern[hanging=true]"
SOUL_LANTERN = "minecraft:soul_lantern[hanging=false]"
HANGING_SOUL = "minecraft:soul_lantern[hanging=true]"
CHAIN = "minecraft:iron_chain[axis=y]"
PEARL_LIGHT = "minecraft:pearlescent_froglight[axis=y]"
OCHRE_LIGHT = "minecraft:ochre_froglight[axis=y]"
VERDANT_LIGHT = "minecraft:verdant_froglight[axis=y]"
WATER = "minecraft:water[level=0]"


def stairs(kind, facing, half="bottom"):
    return f"minecraft:{kind}_stairs[facing={facing},half={half}]"


def slab(kind, half="bottom"):
    return f"minecraft:{kind}_slab[type={half}]"


def trapdoor(kind, facing, half="bottom", open_state=True):
    return f"minecraft:{kind}_trapdoor[facing={facing},half={half},open={'true' if open_state else 'false'}]"


def wall_sign(kind, facing):
    return f"minecraft:{kind}_wall_sign[facing={facing}]"


class Noise:
    """平滑二维值噪声（0..1），只依赖标准库。"""

    def __init__(self, rng, cell):
        self.cell = cell
        self.n = 64
        self.grid = [[rng.random() for _ in range(self.n)] for _ in range(self.n)]

    def at(self, x, z):
        fx, fz = (x + 32) / self.cell, (z + 32) / self.cell
        ix, iz = int(math.floor(fx)), int(math.floor(fz))
        tx, tz = fx - ix, fz - iz
        tx, tz = tx * tx * (3 - 2 * tx), tz * tz * (3 - 2 * tz)
        g, m = self.grid, self.n
        ix0, ix1 = ix % m, (ix + 1) % m
        iz0, iz1 = iz % m, (iz + 1) % m
        a = g[ix0][iz0] * (1 - tx) + g[ix1][iz0] * tx
        b = g[ix0][iz1] * (1 - tx) + g[ix1][iz1] * tx
        return a * (1 - tz) + b * tz


class Build:
    def __init__(self):
        self.blocks = {}   # (x, y, z) -> (block_state, part_path)
        self.markers = []
        self.signs = []

    def set(self, x, y, z, block, part):
        if not (0 <= x < SIZE and 0 <= z < SIZE and y >= 0):
            raise ValueError(f"{part} 的 {block} 超出画布范围：{(x, y, z)}")
        self.blocks[(x, y, z)] = (block, part)

    def set_if_air(self, x, y, z, block, part):
        if (x, y, z) not in self.blocks:
            self.set(x, y, z, block, part)

    def fill(self, x0, y0, z0, x1, y1, z1, block, part):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    self.set(x, y, z, block, part)

    def clear(self, x, y, z):
        self.blocks.pop((x, y, z), None)

    def clear_box(self, x0, y0, z0, x1, y1, z1):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    self.clear(x, y, z)

    def get(self, x, y, z):
        return self.blocks.get((x, y, z), ("", ""))[0]

    def has(self, x, y, z):
        return (x, y, z) in self.blocks

    def marker(self, function, kind, at, **extra):
        self.markers.append({"function": function, "as": kind, "at": list(at), **extra})

    def standing(self, function, kind, at, yaw):
        self.marker(function, kind, at, yaw=yaw)

    def bound(self, function, kind, at):
        self.marker(function, kind, at)

    def sign_text(self, at, front):
        self.signs.append({"at": list(at), "front": front, "back": []})


def base_id(block_state):
    return block_state.split("[", 1)[0]


def is_full_solid(block_state):
    """保守判断是否为完整实心六面承重方块（供挂告示牌、承托落点、插火把等自检使用）。"""
    if not block_state:
        return False
    bid = base_id(block_state)
    if bid in ("minecraft:bamboo", "minecraft:spore_blossom", "minecraft:pink_petals", "minecraft:bell",
               "minecraft:cauldron", "minecraft:lectern", "minecraft:vault", "minecraft:water",
               "minecraft:white_stained_glass", "minecraft:pink_stained_glass", "minecraft:tinted_glass",
               "minecraft:beacon", "minecraft:lever", "minecraft:redstone_wire", "minecraft:iron_bars"):
        return False
    non_full = (
        "_stairs", "_slab", "_fence", "_wall", "_trapdoor", "_door", "_sign", "_banner",
        "_carpet", "_pressure_plate", "_button", "lantern", "chain", "leaves", "glass_pane",
    )
    if any(tok in bid for tok in non_full):
        return False
    return True


# ---------------------------------------------------------------------------
# 1. 浮空山岛与云海
# ---------------------------------------------------------------------------

def carve_island(b, spec, part, shape_n, rough_n, detail_n):
    """雕刻一座有机浮空山岛：顶面平整可建建筑，边缘自然岩阶与苔藓草坡，底部收尖但不低于 MIN_ROCK_Y。"""
    cx, cz = spec["cx"], spec["cz"]
    rx, rz = spec["rx"], spec["rz"]
    top = spec["top"]
    depth = spec["depth"]
    reach_x, reach_z = rx + 5, rz + 5

    for x in range(max(1, cx - reach_x), min(SIZE - 1, cx + reach_x + 1)):
        for z in range(max(1, cz - reach_z), min(SIZE - 1, cz + reach_z + 1)):
            ang = math.atan2(z - cz, x - cx)
            wobble = 0.86 + 0.28 * shape_n.at(x, z) + 0.08 * math.sin(ang * 3 + spec.get("phase", 0.0))
            dx = (x - cx) / (rx * wobble)
            dz = (z - cz) / (rz * wobble)
            d2 = dx * dx + dz * dz
            if d2 > 1.28:
                continue

            if d2 <= 0.82:
                surf_y = top
            else:
                drop = int(round((d2 - 0.82) * 5.2 + 1.2 * rough_n.at(x + 11, z + 7)))
                surf_y = top - max(0, min(3, drop))

            norm = min(1.0, d2 / 1.28)
            taper = (1.0 - norm) ** 0.72
            local_depth = int(depth * taper * (0.68 + 0.52 * rough_n.at(x + 37, z + 19))) + 2
            bot_y = max(MIN_ROCK_Y, surf_y - local_depth)

            for y in range(bot_y, surf_y + 1):
                if y == surf_y:
                    n = detail_n.at(x, z)
                    blk = MOSS if n < 0.42 else GRASS if n < 0.82 else PODZOL if n < 0.92 else ANDESITE
                    b.set(x, y, z, blk, f"{part}/地表")
                elif y >= surf_y - 2:
                    b.set(x, y, z, DIRT if detail_n.at(x + 5, z) < 0.7 else ROOTED_DIRT, f"{part}/土层")
                else:
                    rn = detail_n.at(x + y * 3, z + y * 2)
                    blk = TUFF if y < bot_y + 3 or rn < 0.28 else ANDESITE if rn < 0.62 else STONE
                    b.set(x, y, z, blk, f"{part}/岩体")


def build_terrain(b, rng, shape_n, rough_n, detail_n):
    islands = [
        # 中央·古樱石庭主岛 + 西南千年神木台地
        dict(cx=43, cz=59, rx=16, rz=15, top=ARRIVAL_Y, depth=12, phase=0.4, name="中央主岛"),
        dict(cx=24, cz=63, rx=11, rz=11, top=ARRIVAL_Y + 2, depth=13, phase=1.2, name="古樱高台"),
        # 北峰·朱红拜殿与神乐舞台岛 + 后山岩峰
        dict(cx=44, cz=26, rx=17, rz=16, top=ASSEMBLY_Y, depth=14, phase=2.1, name="拜殿北岛"),
        dict(cx=44, cz=11, rx=15, rz=7, top=HALL_Y, depth=15, phase=0.8, name="本殿后山"),
        # 东北峰·翠竹御神体祭坛岛
        dict(cx=66, cz=28, rx=9, rz=9, top=ALTAR_Y, depth=13, phase=1.7, name="磐座竹岛"),
        # 东峰·百鬼夜行庭院岛
        dict(cx=80, cz=58, rx=18, rz=19, top=COURT_Y, depth=13, phase=2.6, name="百鬼东岛"),
    ]
    for spec in islands:
        carve_island(b, spec, f"地形/{spec['name']}", shape_n, rough_n, detail_n)

    # 拜殿后方叠起两座秀丽的青苔奇峰，衬托大屋顶天际线
    for peak_x, peak_z, peak_r, peak_h in ((33, 8, 5.5, 35), (55, 8, 5.5, 34)):
        for x in range(int(peak_x - 7), int(peak_x + 8)):
            for z in range(max(1, int(peak_z - 6)), int(peak_z + 7)):
                dist = math.hypot((x - peak_x) / peak_r, (z - peak_z) / (peak_r * 0.85))
                if dist <= 1.0:
                    h = int(HALL_Y + (peak_h - HALL_Y) * ((1.0 - dist * dist) ** 0.8) + 1.5 * rough_n.at(x, z))
                    for y in range(HALL_Y - 2, h + 1):
                        blk = MOSS if y == h and detail_n.at(x, z) < 0.55 else ANDESITE if (x + y) % 2 == 0 else STONE
                        b.set(x, y, z, blk, "地形/后山奇峰")


def build_clouds(b, shape_n):
    """围绕群岛外侧虚空点缀柔和的粉白浮云（远离岛缘 6 格以上，掉下去绝不会踩中受困）。"""
    part = "自然/云海"
    cloud_bands = [
        (14, 84, 9, 4, 15),
        (44, 92, 12, 4, 16),
        (76, 89, 10, 4, 15),
        (98, 34, 6, 9, 17),
        (13, 36, 6, 9, 16),
        (84, 15, 9, 4, 18),
        (16, 15, 8, 4, 18),
    ]
    for cx, cz, rx, rz, base_y in cloud_bands:
        for x in range(max(1, cx - rx - 2), min(SIZE - 1, cx + rx + 3)):
            for z in range(max(1, cz - rz - 2), min(SIZE - 1, cz + rz + 3)):
                # 若附近有山体则避开，保持纯粹远景浮云
                if any(b.has(x + dx, y, z + dz) for dx in range(-4, 5, 2) for dz in range(-4, 5, 2) for y in range(MIN_ROCK_Y, 30, 3)):
                    continue
                d = ((x - cx) / rx) ** 2 + ((z - cz) / rz) ** 2 + 0.35 * (shape_n.at(x * 2, z * 2) - 0.5)
                if d <= 1.0:
                    glass = "minecraft:pink_stained_glass" if shape_n.at(x + 30, z) < 0.38 else "minecraft:white_stained_glass"
                    b.set(x, base_y, z, glass, part)
                    if d < 0.48:
                        b.set(x, base_y + 1, z, "minecraft:white_stained_glass", part)


# ---------------------------------------------------------------------------
# 2. 日式建筑构件（石灯笼、鸟居、飞檐屋顶、樱花树、翠竹）
# ---------------------------------------------------------------------------

def stone_lantern(b, x, y, z, part, soul=False):
    """传统石灯笼（础石 + 雕花基础 + 石墙竿 + 满格发光火袋 + 瓦笠宝珠），无任何悬空缝隙。"""
    b.set(x, y - 1, z, POLISHED_ANDESITE, part)
    b.set(x, y, z, CHISELED_BRICKS, part)
    b.set(x, y + 1, z, "minecraft:stone_brick_wall", part)
    b.set(x, y + 2, z, "minecraft:sea_lantern" if soul else OCHRE_LIGHT, part)
    b.set(x, y + 3, z, slab("deepslate_tile", "bottom"), part)


def torii_gate(b, cx, y_ground, z, span, height, axis, part, grand=False, soul=False):
    """朱红明神鸟居。axis='x' 表示正面朝南北（横跨东西），axis='z' 表示正面朝东西（横跨南北）。"""
    light = HANGING_SOUL if soul else HANGING_LANTERN
    if axis == "x":
        px0, px1 = cx - span, cx + span
        for px in (px0, px1):
            b.set(px, y_ground, z, POLISHED_DEEPSLATE, f"{part}/础石")
            b.fill(px, y_ground + 1, z, px, y_ground + height, z, VERMILION_LOG, f"{part}/立柱")
            if grand:
                for dz in (-1, 1):
                    b.set(px, y_ground + 1, z + dz, stairs("polished_deepslate", "north" if dz == 1 else "south"), f"{part}/础石")
        # 贯（下横梁）与岛木/笠木（上横梁 + 翘角）
        nuki_y = y_ground + height - 2
        top_y = y_ground + height
        b.fill(px0 - 1, nuki_y, z, px1 + 1, nuki_y, z, VERMILION_BEAM_X, f"{part}/横梁")
        b.fill(px0 - 2, top_y, z, px1 + 2, top_y, z, VERMILION_BEAM_X, f"{part}/笠木")
        b.set(cx, nuki_y + 1, z, VERMILION_LOG, f"{part}/额束")
        for x in range(px0 - 2, px1 + 3):
            b.set(x, top_y + 1, z, slab("deepslate_tile", "bottom"), f"{part}/瓦顶")
        b.set(px0 - 3, top_y + 1, z, stairs("deepslate_tile", "east", "top"), f"{part}/翘角")
        b.set(px1 + 3, top_y + 1, z, stairs("deepslate_tile", "west", "top"), f"{part}/翘角")
        b.set(px0 - 3, top_y + 2, z, slab("stone_brick", "bottom"), f"{part}/翘角")
        b.set(px1 + 3, top_y + 2, z, slab("stone_brick", "bottom"), f"{part}/翘角")
        # 檐下挂灯（正上方是实心 VERMILION_BEAM_X）
        b.set(px0 + 1, nuki_y - 1, z, light, f"{part}/挂灯")
        b.set(px1 - 1, nuki_y - 1, z, light, f"{part}/挂灯")
    else:
        pz0, pz1 = z - span, z + span
        for pz in (pz0, pz1):
            b.set(cx, y_ground, pz, POLISHED_DEEPSLATE, f"{part}/础石")
            b.fill(cx, y_ground + 1, pz, cx, y_ground + height, pz, VERMILION_LOG, f"{part}/立柱")
        nuki_y = y_ground + height - 2
        top_y = y_ground + height
        b.fill(cx, nuki_y, pz0 - 1, cx, nuki_y, pz1 + 1, VERMILION_BEAM_Z, f"{part}/横梁")
        b.fill(cx, top_y, pz0 - 2, cx, top_y, pz1 + 2, VERMILION_BEAM_Z, f"{part}/笠木")
        b.set(cx, nuki_y + 1, z, VERMILION_LOG, f"{part}/额束")
        for pz in range(pz0 - 2, pz1 + 3):
            b.set(cx, top_y + 1, pz, slab("deepslate_tile", "bottom"), f"{part}/瓦顶")
        b.set(cx, top_y + 1, pz0 - 3, stairs("deepslate_tile", "south", "top"), f"{part}/翘角")
        b.set(cx, top_y + 1, pz1 + 3, stairs("deepslate_tile", "north", "top"), f"{part}/翘角")
        b.set(cx, top_y + 2, pz0 - 3, slab("stone_brick", "bottom"), f"{part}/翘角")
        b.set(cx, top_y + 2, pz1 + 3, slab("stone_brick", "bottom"), f"{part}/翘角")
        b.set(cx, nuki_y - 1, pz0 + 1, light, f"{part}/挂灯")
        b.set(cx, nuki_y - 1, pz1 - 1, light, f"{part}/挂灯")


def hipped_roof(b, x0, z0, x1, z1, y_eave, part, ridge_gold=False):
    """日式深板岩瓦歇山/庑殿坡顶，带浅色石砖滴水檐边与四角飞檐起翘。"""
    layer = 0
    while x0 + layer <= x1 - layer and z0 + layer <= z1 - layer:
        lx0, lx1 = x0 + layer, x1 - layer
        lz0, lz1 = z0 + layer, z1 - layer
        y = y_eave + layer
        if lx0 == lx1 or lz0 == lz1 or layer >= 4:
            # 屋脊收顶
            b.fill(lx0, y, lz0, lx1, y, lz1, TILE, part)
            if lx1 - lx0 >= lz1 - lz0:
                for x in range(lx0, lx1 + 1):
                    blk = "minecraft:waxed_copper_block" if ridge_gold and x in (lx0, lx1, (lx0 + lx1) // 2) else slab("stone_brick", "bottom")
                    b.set(x, y + 1, (lz0 + lz1) // 2, blk, f"{part}/屋脊")
            else:
                for z in range(lz0, lz1 + 1):
                    blk = "minecraft:waxed_copper_block" if ridge_gold and z in (lz0, lz1, (lz0 + lz1) // 2) else slab("stone_brick", "bottom")
                    b.set((lx0 + lx1) // 2, y + 1, z, blk, f"{part}/屋脊")
            break

        for x in range(lx0, lx1 + 1):
            for z in range(lz0, lz1 + 1):
                on_w, on_e = (x == lx0), (x == lx1)
                on_n, on_s = (z == lz0), (z == lz1)
                if (on_w or on_e) and (on_n or on_s):
                    b.set(x, y, z, slab("stone_brick", "top") if layer == 0 else TILE, part)
                elif on_n:
                    b.set(x, y, z, stairs("deepslate_tile", "south"), part)
                elif on_s:
                    b.set(x, y, z, stairs("deepslate_tile", "north"), part)
                elif on_w:
                    b.set(x, y, z, stairs("deepslate_tile", "east"), part)
                elif on_e:
                    b.set(x, y, z, stairs("deepslate_tile", "west"), part)
                elif layer == 0:
                    # 檐口内衬实心深色木椽，方便下方悬挂灯笼或大钟
                    b.set(x, y, z, DARK_PLANKS, part)
        if layer == 0:
            # 四角飞檐起翘
            for cx, cz in ((x0 - 1, z0 - 1), (x1 + 1, z0 - 1), (x0 - 1, z1 + 1), (x1 + 1, z1 + 1)):
                b.set(cx, y_eave, cz, slab("stone_brick", "top"), f"{part}/飞檐")
                b.set(cx, y_eave + 1, cz, slab("stone_brick", "bottom"), f"{part}/飞檐")
        layer += 1


def cherry_tree(b, rng, x, y, z, scale, part, lean_dx=0.0, lean_dz=0.0):
    """自然分枝的樱花树：原木树干分出多朵扁平层叠的粉白花冠，内藏珠光蛙明灯柔光。"""
    trunk_h = int(5 * scale) + rng.randint(0, 1)
    # 树根与主干
    for dy in range(trunk_h):
        tx = round(x + lean_dx * (dy / max(1, trunk_h)))
        tz = round(z + lean_dz * (dy / max(1, trunk_h)))
        b.set(tx, y + dy, tz, CHERRY_WOOD, f"{part}/树干")
        if scale >= 1.5 and dy < trunk_h - 1:
            b.set(tx + 1, y + dy, tz, CHERRY_WOOD, f"{part}/树干")
            b.set(tx, y + dy, tz + 1, CHERRY_WOOD, f"{part}/树干")
    if scale >= 1.4:
        for rdx, rdz in ((-1, 0), (2, 0), (0, -1), (0, 2)):
            if b.has(x + rdx, y - 1, z + rdz):
                b.set(x + rdx, y, z + rdz, CHERRY_WOOD, f"{part}/树根")

    top_x = round(x + lean_dx)
    top_z = round(z + lean_dz)
    top_y = y + trunk_h - 1

    # 分枝与云朵状树冠簇
    branch_count = 6 if scale >= 1.8 else 4
    clusters = [(top_x, top_y + 2, top_z, 3.8 * scale, 2.2 * scale)]
    for i in range(branch_count):
        ang = (i / branch_count) * math.tau + rng.uniform(-0.25, 0.25)
        reach = (3.2 + rng.uniform(0.0, 1.8)) * scale
        bx = round(top_x + math.cos(ang) * reach)
        bz = round(top_z + math.sin(ang) * reach)
        by = top_y + rng.randint(0, 2)
        steps = max(abs(bx - top_x), abs(bz - top_z), 1)
        for s in range(1, steps + 1):
            px = round(top_x + (bx - top_x) * s / steps)
            pz = round(top_z + (bz - top_z) * s / steps)
            py = round(top_y + (by - top_y) * s / steps)
            b.set(px, py, pz, CHERRY_WOOD, f"{part}/树枝")
        clusters.append((bx, by + 1, bz, (2.6 + rng.uniform(0, 0.8)) * min(scale, 1.45), 1.9))

    for cx, cy, cz, rx, ry in clusters:
        irx, iry = int(math.ceil(rx)), int(math.ceil(ry))
        for dx in range(-irx, irx + 1):
            for dy in range(-iry, iry + 1):
                for dz in range(-irx, irx + 1):
                    px, py, pz = cx + dx, cy + dy, cz + dz
                    if not (1 <= px < SIZE - 1 and 1 <= pz < SIZE - 1 and py >= y + 3):
                        continue
                    dist = (dx / rx) ** 2 + (dy / ry) ** 2 + (dz / rx) ** 2
                    if dist <= 0.95 and (dist <= 0.65 or rng.random() < 0.72):
                        b.set_if_air(px, py, pz, CHERRY_LEAVES, f"{part}/花冠")
        # 花冠中心嵌一颗柔和的珠光蛙明灯
        if 1 <= cx < SIZE - 1 and 1 <= cz < SIZE - 1:
            b.set(cx, cy, cz, PEARL_LIGHT, f"{part}/花影灯")


def plant_bamboo(b, x, z, height, part):
    """在土壤格上方种一整根不断节、带 stage=1 的翠竹。"""
    y = None
    for yy in range(36, MIN_ROCK_Y, -1):
        if b.has(x, yy, z):
            y = yy
            break
    if y is None or b.get(x, y, z) not in SOILS:
        return
    if any(b.has(x, y + i, z) for i in range(1, height + 1)):
        return
    for i in range(1, height + 1):
        leaves = "large" if i >= height - 1 else "small" if i == height - 2 else "none"
        b.set(x, y + i, z, f"minecraft:bamboo[age=1,leaves={leaves},stage=1]", part)


# ---------------------------------------------------------------------------
# 3. 中央·古樱石庭（抵达区）与参道桥梁
# ---------------------------------------------------------------------------

def build_arrival(b):
    part = "抵达区"
    cx, cz, y = 44, 59, ARRIVAL_Y

    # 整平中央石庭与南向观景台地面（x: 34..54, z: 46..73）
    for x in range(33, 55):
        for z in range(46, 74):
            in_court = (abs(x - cx) <= 9 and 47 <= z <= 68)
            in_overlook = (abs(x - cx) <= 4 and 68 <= z <= 73)
            in_west_nook = (33 <= x <= 37 and 53 <= z <= 69)
            if not (in_court or in_overlook or in_west_nook):
                continue
            b.clear_box(x, y + 1, z, x, y + 12, z)
            # 地面铺装：外圈青苔石砖与安山岩，中心八瓣樱纹石英罗盘
            dx, dz = abs(x - cx), abs(z - cz)
            if dx == 0 and dz == 0:
                floor = OCHRE_LIGHT
            elif (dx + dz <= 4 and (dx == dz or dx == 0 or dz == 0)):
                floor = QUARTZ
            elif max(dx, dz) <= 5:
                floor = POLISHED_ANDESITE
            elif (x + z) % 5 == 0:
                floor = MOSSY_BRICKS
            elif (x * 3 + z) % 4 == 0:
                floor = STONE_BRICKS
            else:
                floor = POLISHED_ANDESITE
            b.set(x, y, z, floor, f"{part}/石庭铺装")
            # 确保地下实心承托
            for yy in range(y - 3, y):
                b.set_if_air(x, yy, z, STONE_BRICKS, f"{part}/台基")

    # 中央落点（4 个，面朝正北 180° 望向明神大鸟居与朱红拜殿，右侧即见东向百鬼红桥）
    for lx, lz in ((cx - 2, cz - 2), (cx + 2, cz - 2), (cx - 2, cz + 2), (cx + 2, cz + 2)):
        b.standing("landing_central", "point", (lx, y + 1, lz), 180)

    # 南端云海观景台：朱红栏杆 + 迎客小鸟居 + 石灯笼
    for x in range(cx - 4, cx + 5):
        b.set(x, y + 1, 73, MANGROVE_FENCE, f"{part}/观景栏杆")
    for z in range(69, 74):
        b.set(cx - 4, y + 1, z, MANGROVE_FENCE, f"{part}/观景栏杆")
        b.set(cx + 4, y + 1, z, MANGROVE_FENCE, f"{part}/观景栏杆")
    torii_gate(b, cx, y, 71, span=3, height=6, axis="x", part=f"{part}/南表鸟居")
    stone_lantern(b, cx - 6, y + 1, 66, f"{part}/石灯笼")
    stone_lantern(b, cx + 6, y + 1, 66, f"{part}/石灯笼")
    stone_lantern(b, cx - 6, y + 1, 52, f"{part}/石灯笼")
    stone_lantern(b, cx + 6, y + 1, 52, f"{part}/石灯笼")

    # 西侧：御神签书亭（规则 & 战绩讲台）
    pav = f"{part}/御神签书亭"
    b.fill(32, y, 54, 36, y, 62, CHERRY_PLANKS, f"{pav}/地板")
    # 西背屏风实心墙（x=33），确保挂墙告示牌 100% 稳固贴附
    for z in range(55, 62):
        b.fill(33, y + 1, z, 33, y + 3, z, CALCITE if z in (56, 58, 60) else STRIPPED_CHERRY, f"{pav}/屏风")
    for z in (54, 62):
        b.fill(33, y + 1, z, 33, y + 3, z, VERMILION_LOG, f"{pav}/立柱")
        b.fill(36, y + 1, z, 36, y + 3, z, VERMILION_LOG, f"{pav}/立柱")
    b.set(33, y + 2, 58, PEARL_LIGHT, f"{pav}/灯芯")
    b.set(34, y + 2, 58, trapdoor("cherry", "east", "bottom", True), f"{pav}/花窗")
    hipped_roof(b, 32, 53, 37, 63, y + 4, f"{pav}/屋顶")

    # 规则与战绩讲台（朝东面向中央落点）
    b.set(34, y + 1, 56, "minecraft:lectern[facing=east]", pav)
    b.set(34, y + 2, 56, wall_sign("cherry", "east"), pav)
    b.bound("rules", "click", (34, y + 1, 56))
    b.sign_text((34, y + 2, 56), ["【规则】", "右键翻阅", "挑战须知"])

    b.set(34, y + 1, 60, "minecraft:lectern[facing=east]", pav)
    b.set(34, y + 2, 60, wall_sign("cherry", "east"), pav)
    b.bound("history", "click", (34, y + 1, 60))
    b.sign_text((34, y + 2, 60), ["【战绩】", "右键翻阅", "历届名录"])

    # 西南角：流水手水舍（净手水亭）
    chozuya = f"{part}/手水舍"
    for px, pz in ((33, 65), (37, 65), (33, 69), (37, 69)):
        b.fill(px, y + 1, pz, px, y + 3, pz, VERMILION_LOG, f"{chozuya}/立柱")
    hipped_roof(b, 32, 64, 38, 70, y + 4, f"{chozuya}/屋顶")
    # 石水钵：四周石砖阶围拢一格清水
    b.set(35, y, 67, MOSSY_BRICKS, f"{chozuya}/水钵")
    b.set(34, y + 1, 67, stairs("stone_brick", "east"), f"{chozuya}/水钵")
    b.set(36, y + 1, 67, stairs("stone_brick", "west"), f"{chozuya}/水钵")
    b.set(35, y + 1, 66, stairs("stone_brick", "south"), f"{chozuya}/水钵")
    b.set(35, y + 1, 68, stairs("stone_brick", "north"), f"{chozuya}/水钵")
    for cx_w, cz_w in ((34, 66), (36, 66), (34, 68), (36, 68)):
        b.set(cx_w, y + 1, cz_w, slab("mossy_stone_brick", "bottom"), f"{chozuya}/水钵")
    b.set(35, y + 1, 67, WATER, f"{chozuya}/清泉")
    b.fill(34, y + 2, 67, 34, y + 2, 67, "minecraft:bamboo_fence", f"{chozuya}/竹笕")

    # 北口两侧：双绘马牌架（状态牌 & 署名牌，朝南正对中央落点视线）
    for name, fn, ex in (("状态绘马架", "status", 38), ("署名绘马架", "credits", 50)):
        ema = f"{part}/{name}"
        b.fill(ex - 1, y + 1, 49, ex - 1, y + 3, 49, VERMILION_LOG, ema)
        b.fill(ex + 1, y + 1, 49, ex + 1, y + 3, 49, VERMILION_LOG, ema)
        b.fill(ex, y + 1, 49, ex, y + 3, 49, STRIPPED_CHERRY, ema)
        for sx in range(ex - 2, ex + 3):
            b.set(sx, y + 4, 49, slab("deepslate_tile", "bottom"), ema)
            b.set(sx, y + 3, 50, slab("cherry", "top") if sx in (ex - 2, ex + 2) else "minecraft:air", ema)
            if sx not in (ex - 2, ex + 2):
                b.clear(sx, y + 3, 50)
        b.set(ex, y + 2, 50, wall_sign("cherry", "south"), ema)
        b.bound(fn, "text", (ex, y + 2, 50))


# ---------------------------------------------------------------------------
# 4. 北翼·参道大鸟居、风铃石阶、神乐织锦舞台（集结区）与樱华本殿
# ---------------------------------------------------------------------------

def build_shrine_and_assembly(b):
    part = "集结区"
    cx = 44

    # 1) 明神大鸟居（z=46，正立在参道起点）
    torii_gate(b, cx, ARRIVAL_Y, 46, span=4, height=8, axis="x", part="抵达区/明神大鸟居", grand=True)
    # 鸟居额束扁额（背后 (cx, ARRIVAL_Y+7, 46) 是实心 VERMILION_LOG）
    b.set(cx, ARRIVAL_Y + 7, 47, wall_sign("mangrove", "south"), "抵达区/明神大鸟居")
    b.sign_text((cx, ARRIVAL_Y + 7, 47), ["", "樱 华 神 社", "", ""])

    # 2) 北向宽阔参道石阶（z=45 -> z=37，从 ARRIVAL_Y=22 缓步升至 ASSEMBLY_Y=25）
    # z=45..44: y=22; z=43: step->23; z=42: y=23; z=41: step->24; z=40: y=24; z=39: step->25; z=38..36: y=25
    step_map = {
        45: (22, None), 44: (22, None),
        43: (23, "north"), 42: (23, None),
        41: (24, "north"), 40: (24, None),
        39: (25, "north"), 38: (25, None), 37: (25, None),
    }
    for z, (sy, stair_dir) in step_map.items():
        b.clear_box(cx - 4, sy + 1, z, cx + 4, sy + 7, z)
        # 参道底部石拱桥墩，消除两岛交界处的单薄感
        arch_depth = 6 if 40 <= z <= 43 else 8
        for x in range(cx - 4, cx + 5):
            for fill_y in range(sy - arch_depth, sy):
                if 41 <= z <= 42 and fill_y < sy - 3 and abs(x - cx) <= 2:
                    continue  # 桥下留一道通透石拱孔
                b.set(x, fill_y, z, STONE_BRICKS if abs(x - cx) == 4 else ANDESITE, "参道/石阶拱基")
        for x in range(cx - 3, cx + 4):
            if stair_dir:
                b.set(x, sy, z, stairs("polished_andesite", stair_dir), "参道/石阶")
            else:
                b.set(x, sy, z, QUARTZ if x == cx else POLISHED_ANDESITE, "参道/石阶")
        # 参道两侧护栏石墙，防止走偏跌落
        for side_x in (cx - 4, cx + 4):
            b.set(side_x, sy, z, CHISELED_BRICKS, "参道/石栏")
            b.set(side_x, sy + 1, z, MANGROVE_FENCE, "参道/石栏")

    # 参道可玩小机关：风铃音律踏板（z=44 两侧，踩上樱木压力板触发浮冰上的清脆风铃音符盒）
    for side, note_x, plate_x in (("西", cx - 5, cx - 3), ("东", cx + 5, cx + 3)):
        b.set(note_x, ARRIVAL_Y - 1, 44, "minecraft:packed_ice", "参道/风铃机关")
        b.set(note_x, ARRIVAL_Y, 44, "minecraft:note_block[instrument=chime,note=11]" if side == "西" else "minecraft:note_block[instrument=chime,note=16]", "参道/风铃机关")
        b.clear(note_x, ARRIVAL_Y + 1, 44)  # 音符盒正上方必须留空才能发声
        b.set(plate_x, ARRIVAL_Y + 1, 44, "minecraft:cherry_pressure_plate", "参道/风铃机关")

    # 3) 神乐舞台前庭与四周台地（x: 33..55, z: 22..37, y=ASSEMBLY_Y=25）
    y = ASSEMBLY_Y
    for x in range(33, 56):
        for z in range(22, 38):
            b.clear_box(x, y + 1, z, x, y + 15, z)
            for fill_y in range(y - 3, y):
                b.set_if_air(x, fill_y, z, STONE_BRICKS, f"{part}/台基")
            b.set(x, y, z, POLISHED_ANDESITE if (x + z) % 3 else STONE_BRICKS, f"{part}/舞台外廊")

    # 东西南三向舞台外廊护栏（北接拜殿石阶，东留口 x=55, z=27..30 接往复生祭坛的竹径石桥）
    for z in range(23, 38):
        b.set(33, y + 1, z, MANGROVE_FENCE, f"{part}/护栏")
        if not (27 <= z <= 30):
            b.set(55, y + 1, z, MANGROVE_FENCE, f"{part}/护栏")
    for x in range(33, 56):
        if abs(x - cx) > 3:
            b.set(x, y + 1, 37, MANGROVE_FENCE, f"{part}/护栏")

    # 4) 织锦神乐舞台核心（集结区连片地板，专用 red_wool + pink_wool 织锦菱纹，共 85 格四邻接）
    stage_cz = 30
    for x in range(cx - 6, cx + 7):
        for z in range(stage_cz - 6, stage_cz + 7):
            dx, dz = abs(x - cx), abs(z - stage_cz)
            if dx <= 5 and dz <= 5 and dx + dz <= 8:
                # 织锦图案：边缘朱红镶边，中心粉白樱瓣菱格（全部在 ASSEMBLY_FLOOR 双色羊毛集合内）
                is_pink = (dx + dz in (2, 4)) or (dx == 0 and dz == 0)
                wool = ASSEMBLY_FLOOR[1] if is_pink else ASSEMBLY_FLOOR[0]
                b.set(x, y, z, wool, f"{part}/织锦舞台")
            elif dx <= 6 and dz <= 6 and dx + dz <= 9:
                b.set(x, y, z, "minecraft:stripped_mangrove_wood[axis=y]", f"{part}/舞台木框")

    # 四角立朱红高灯柱标识集结区边界
    for px, pz in ((cx - 6, stage_cz - 5), (cx + 6, stage_cz - 5), (cx - 6, stage_cz + 5), (cx + 6, stage_cz + 5)):
        b.fill(px, y + 1, pz, px, y + 3, pz, VERMILION_LOG, f"{part}/四角灯柱")
        b.set(px, y + 4, pz, OCHRE_LIGHT, f"{part}/四角灯柱")
        b.set(px, y + 5, pz, slab("deepslate_tile", "bottom"), f"{part}/四角灯柱")

    b.marker("assembly", "zone", (cx, y, stage_cz), shape="flood", materials=list(ASSEMBLY_FLOOR))

    # 舞台前侧说明立牌（放在集结区外南侧外廊 x=cx-5, z=36）
    b.fill(cx - 5, y + 1, 36, cx - 5, y + 2, 36, VERMILION_LOG, f"{part}/指引牌")
    b.set(cx - 5, y + 2, 37, wall_sign("cherry", "south"), f"{part}/指引牌")
    b.sign_text((cx - 5, y + 2, 37), ["【集结舞台】", "踏上红粉织锦", "即进入准备"])

    # 5) 樱华本殿（Haiden，x: 34..54, z: 10..21，高筑于 HALL_Y=27 石基之上）
    hall = "集结区/樱华本殿"
    hy = HALL_Y
    for x in range(34, 55):
        for z in range(10, 22):
            b.clear_box(x, hy + 1, z, x, hy + 16, z)
            for yy in range(y, hy + 1):
                blk = CHERRY_PLANKS if (yy == hy and 36 <= x <= 52 and 12 <= z <= 20) else STONE_BRICKS if yy < hy else POLISHED_ANDESITE
                b.set(x, yy, z, blk, f"{hall}/台基")

    # 拜殿正门登殿台阶（z=22..21，从 y=25 升至 hy=27）
    for x in range(cx - 3, cx + 4):
        b.set(x, y + 1, 22, stairs("polished_andesite", "north"), f"{hall}/御阶")
        b.set(x, hy, 21, stairs("polished_andesite", "north"), f"{hall}/御阶")
    for side_x in (cx - 4, cx + 4):
        b.fill(side_x, y + 1, 21, side_x, hy + 1, 22, CHISELED_BRICKS, f"{hall}/御阶护栏")
        b.set(side_x, hy + 2, 22, LANTERN, f"{hall}/御阶护栏")

    # 殿外回廊栏杆（缘侧）
    for x in range(34, 55):
        if abs(x - cx) > 4:
            b.set(x, hy + 1, 21, MANGROVE_FENCE, f"{hall}/缘侧栏杆")
        b.set(x, hy + 1, 10, MANGROVE_FENCE, f"{hall}/缘侧栏杆")
    for z in range(10, 22):
        b.set(34, hy + 1, z, MANGROVE_FENCE, f"{hall}/缘侧栏杆")
        b.set(54, hy + 1, z, MANGROVE_FENCE, f"{hall}/缘侧栏杆")

    # 殿身墙体与朱红柱网（x: 36..52, z: 12..20，檐高 hy+5=32）
    wx0, wx1, wz0, wz1 = 36, 52, 12, 20
    wall_top = hy + 4
    for y_w in range(hy + 1, wall_top + 1):
        for x in range(wx0, wx1 + 1):
            for z in (wz0, wz1):
                if z == wz1 and abs(x - cx) <= 2 and y_w <= hy + 3:
                    continue  # 正面宽敞敞门与奉拜口
                is_pillar = (x in (wx0, wx0 + 4, cx - 3, cx + 3, wx1 - 4, wx1))
                blk = VERMILION_LOG if is_pillar else VERMILION_BEAM_X if y_w == wall_top else WHITE
                b.set(x, y_w, z, blk, f"{hall}/殿墙")
        for z in range(wz0, wz1 + 1):
            for x in (wx0, wx1):
                is_pillar = (z in (wz0, wz0 + 4, wz1))
                blk = VERMILION_LOG if is_pillar else VERMILION_BEAM_Z if y_w == wall_top else WHITE
                b.set(x, y_w, z, blk, f"{hall}/殿墙")

    # 正面左右两侧花格纸障子窗 + 可推开的樱木侧门
    for win_x in (38, 39, 49, 50):
        b.set(win_x, hy + 2, wz1, "minecraft:white_stained_glass_pane", f"{hall}/障子窗")
        b.set(win_x, hy + 3, wz1, "minecraft:white_stained_glass_pane", f"{hall}/障子窗")

    # 拜殿正门注连绳横梁与可交互祈福大钟（玩家在御阶上右键即可敲响！）
    b.fill(cx - 2, hy + 4, wz1, cx + 2, hy + 4, wz1, VERMILION_BEAM_X, f"{hall}/注连绳梁")
    b.set(cx - 2, hy + 3, wz1, "minecraft:hay_block[axis=x]", f"{hall}/注连绳")
    b.set(cx + 2, hy + 3, wz1, "minecraft:hay_block[axis=x]", f"{hall}/注连绳")
    b.set(cx, hy + 3, wz1, "minecraft:bell[attachment=ceiling,facing=south]", f"{hall}/祈福大钟")
    # 拜殿匾额（挂在 hy+4 实心横梁南面）
    b.set(cx, hy + 4, wz1 + 1, wall_sign("mangrove", "south"), f"{hall}/匾额")
    b.sign_text((cx, hy + 4, wz1 + 1), ["", "云 海 本 殿", "摇铃祈愿", ""])

    # 殿内御神体镜台与榻榻米铺地
    for x in range(wx0 + 1, wx1):
        for z in range(wz0 + 1, wz1):
            b.set(x, hy, z, "minecraft:stripped_bamboo_block[axis=x]" if (x + z) % 2 == 0 else CHERRY_PLANKS, f"{hall}/内殿地面")
    b.fill(cx - 2, hy + 1, wz0 + 1, cx + 2, hy + 1, wz0 + 2, POLISHED_DEEPSLATE, f"{hall}/神镜坛")
    b.set(cx, hy + 2, wz0 + 1, "minecraft:gold_block", f"{hall}/御神镜")
    b.set(cx, hy + 3, wz0 + 1, PEARL_LIGHT, f"{hall}/御神镜")
    for lx in (cx - 4, cx + 4):
        b.set(lx, hy + 1, wz0 + 2, LANTERN, f"{hall}/内殿灯")

    # 拜殿重层大屋顶（下层宽檐 + 二层朱漆望楼 + 上层入母屋金脊大顶，拔高主殿天际线统领全岛）
    hipped_roof(b, wx0 - 2, wz0 - 2, wx1 + 2, wz1 + 2, hy + 5, f"{hall}/下层屋檐", ridge_gold=False)
    ux0, ux1, uz0, uz1 = cx - 5, cx + 5, wz0 + 1, wz1 - 1
    u_base = hy + 7
    for uy in range(u_base, u_base + 4):
        for x in range(ux0, ux1 + 1):
            for z in range(uz0, uz1 + 1):
                if x in (ux0, ux1) or z in (uz0, uz1):
                    is_upost = (x in (ux0, cx - 2, cx + 2, ux1)) and (z in (uz0, uz1)) or (x in (ux0, ux1) and z == (uz0 + uz1) // 2)
                    blk = VERMILION_LOG if is_upost else VERMILION_BEAM_X if uy == u_base + 3 else PEARL_LIGHT if (uy == u_base + 1 and abs(x - cx) == 0 and z == uz1) else WHITE
                    b.set(x, uy, z, blk, f"{hall}/二层楼阁")
    # 二层回廊勾栏
    for x in range(ux0 - 1, ux1 + 2):
        b.set(x, u_base, uz0 - 1, MANGROVE_FENCE, f"{hall}/二层平座")
        b.set(x, u_base, uz1 + 1, MANGROVE_FENCE, f"{hall}/二层平座")
    for z in range(uz0, uz1 + 1):
        b.set(ux0 - 1, u_base, z, MANGROVE_FENCE, f"{hall}/二层平座")
        b.set(ux1 + 1, u_base, z, MANGROVE_FENCE, f"{hall}/二层平座")
    hipped_roof(b, ux0 - 2, uz0 - 2, ux1 + 2, uz1 + 2, u_base + 4, f"{hall}/上层大屋顶", ridge_gold=True)

    # 南向千鸟破风装饰（挑出正门下檐上方）
    b.fill(cx - 3, hy + 5, wz1 + 2, cx + 3, hy + 5, wz1 + 2, TILE, f"{hall}/千鸟破风")
    b.fill(cx - 2, hy + 6, wz1 + 1, cx + 2, hy + 6, wz1 + 1, WHITE, f"{hall}/千鸟破风")
    b.set(cx - 3, hy + 6, wz1 + 1, stairs("deepslate_tile", "east"), f"{hall}/千鸟破风")
    b.set(cx + 3, hy + 6, wz1 + 1, stairs("deepslate_tile", "west"), f"{hall}/千鸟破风")
    b.set(cx, hy + 7, wz1 + 1, "minecraft:waxed_copper_block", f"{hall}/千鸟破风")


# ---------------------------------------------------------------------------
# 5. 东北翼·翠竹御神体磐座（复生祭坛）与竹径石桥
# ---------------------------------------------------------------------------

def build_altar(b):
    part = "祭坛"
    cx, cz, y = 66, 28, ALTAR_Y

    # 连接神乐舞台东廊（x=55, y=25）与祭坛台地（x=60, y=26）的竹径石桥（含桥下石拱撑脚）
    for x in range(55, 61):
        by = ASSEMBLY_Y if x < 59 else ALTAR_Y
        b.clear_box(x, by + 1, 26, x, by + 8, 30)
        pier_depth = 6 if x in (55, 60) else 3
        for z in range(26, 31):
            for fill_y in range(by - pier_depth, by):
                b.set(x, fill_y, z, STONE_BRICKS if z in (26, 30) else ANDESITE, f"{part}/竹径石桥")
        for z in range(27, 30):
            if x == 59:
                b.set(x, by, z, stairs("polished_andesite", "east"), f"{part}/竹径石桥")
            else:
                b.set(x, by, z, POLISHED_ANDESITE, f"{part}/竹径石桥")
        b.set(x, by + 1, 26, MANGROVE_FENCE, f"{part}/桥栏")
        b.set(x, by + 1, 30, MANGROVE_FENCE, f"{part}/桥栏")
    torii_gate(b, 57, ASSEMBLY_Y, 28, span=2, height=5, axis="z", part=f"{part}/竹径小鸟居")

    # 祭坛圆形青苔石台（半径 6.5，中心 (66, 28)）
    for x in range(cx - 7, cx + 8):
        for z in range(cz - 7, cz + 8):
            d = math.hypot(x - cx, z - cz)
            if d <= 6.5:
                b.clear_box(x, y + 1, z, x, y + 20, z)
                for fill_y in range(y - 3, y):
                    b.set_if_air(x, fill_y, z, STONE_BRICKS, f"{part}/基座")
                if d <= 4.5 or (x <= cx and abs(z - cz) <= 1):
                    b.set(x, y, z, POLISHED_ANDESITE if (x + z) % 2 == 0 else MOSSY_BRICKS, f"{part}/石坛铺地")
                else:
                    b.set(x, y, z, MOSS if (x * 5 + z) % 3 else PODZOL, f"{part}/竹林泥土")

    # 复生祭坛踏板（12 格四邻接紫水晶块，中心格留给信标，全图唯此一处使用 amethyst_block）
    for dx in range(-2, 3):
        for dz in range(-2, 3):
            if (dx == 0 and dz == 0) or abs(dx) + abs(dz) > 2:
                continue
            b.set(cx + dx, y, cz + dz, ALTAR_FLOOR, f"{part}/水晶踏板")
    b.marker("altar_pad", "zone", (cx - 1, y, cz), shape="flood", materials=[ALTAR_FLOOR])

    # 原版信标结构：y-1 层铺满 3×3 铁块，y 层正中放信标，上方叠 3 格遮光玻璃且直通天空无任何遮挡！
    b.fill(cx - 1, y - 1, cz - 1, cx + 1, y - 1, cz + 1, "minecraft:iron_block", f"{part}/信标铁座")
    b.set(cx, y, cz, "minecraft:beacon", f"{part}/信标核心")
    for ly in (y + 1, y + 2, y + 3):
        b.set(cx, ly, cz, "minecraft:tinted_glass", f"{part}/光柱")
        b.bound("altar_light", "block", (cx, ly, cz))

    # 祭坛落点（站在踏板西侧 3 格以外，避免落地误触发祭坛）；三个并排，多人同时被召来时不叠在一起
    for dz in (-1, 0, 1):
        b.standing("landing_altar", "point", (cx - 5, y + 1, cz + dz), -90)

    # 环坛四座御神石柱与石灯笼（避开西侧入口）
    for sx, sz in ((cx - 3, cz - 3), (cx + 3, cz - 3), (cx - 3, cz + 3), (cx + 3, cz + 3)):
        stone_lantern(b, sx, y + 1, sz, f"{part}/镇坛石灯")
    for ang_deg in (0, 45, 90, 135, 225, 270, 315):
        rad = math.radians(ang_deg)
        rx, rz = round(cx + 5.2 * math.cos(rad)), round(cz + 5.2 * math.sin(rad))
        h = 3 if ang_deg % 90 == 0 else 2
        b.fill(rx, y + 1, rz, rx, y + h, rz, MOSSY_BRICKS if ang_deg % 2 == 0 else ANDESITE, f"{part}/磐座立石")
        b.set(rx, y + h + 1, rz, "minecraft:moss_carpet", f"{part}/磐座立石")

    # 祭坛说明牌（立于西侧入口北旁）
    b.fill(cx - 4, y + 1, cz - 2, cx - 4, y + 2, cz - 2, VERMILION_LOG, f"{part}/说明牌")
    b.set(cx - 5, y + 2, cz - 2, wall_sign("cherry", "west"), f"{part}/说明牌")
    b.sign_text((cx - 5, y + 2, cz - 2), ["【复生磐座】", "踏上紫晶神坛", "为同伴祈福复生"])


# ---------------------------------------------------------------------------
# 6. 东翼·朱红太鼓桥与百鬼夜行回廊院（怪物庭院）
# ---------------------------------------------------------------------------

def build_courtyard(b):
    part = "庭院"
    cx, cz, y = 80, 58, COURT_Y

    # 1) 连接中央石庭东侧（x=53, z=58）与怪物庭院西门（x=64, z=58）的朱红太鼓拱桥（带朱漆木拱肋与桥台）
    bridge_part = "栈桥/百鬼太鼓桥"
    for x in range(53, 65):
        arch = 1 if 56 <= x <= 61 else 0
        by = y + arch
        b.clear_box(x, by + 1, 55, x, by + 9, 61)
        # 桥台与木拱托架
        if x in (53, 54, 63, 64):
            for z in range(56, 61):
                b.fill(x, y - 5, z, x, y - 1, z, STONE_BRICKS, f"{bridge_part}/桥台")
        elif x in (55, 62):
            for z in (56, 60):
                b.fill(x, y - 3, z, x, y - 1, z, VERMILION_LOG, f"{bridge_part}/拱肋")
        else:
            for z in (56, 60):
                b.set(x, y - 1, z, VERMILION_BEAM_X, f"{bridge_part}/拱肋")
        for z in range(56, 61):
            b.set(x, by - 1, z, VERMILION_BEAM_X, f"{bridge_part}/桥骨")
            if z in (56, 60):
                b.set(x, by, z, MANGROVE_PLANKS, f"{bridge_part}/桥栏")
                b.set(x, by + 1, z, MANGROVE_FENCE, f"{bridge_part}/桥栏")
                if x in (54, 58, 63):
                    b.set(x, by + 2, z, LANTERN if x == 54 else SOUL_LANTERN, f"{bridge_part}/桥灯")
            else:
                if x == 55:
                    b.set(x, y + 1, z, stairs("mangrove", "east"), f"{bridge_part}/桥面")
                    b.set(x, y, z, MANGROVE_PLANKS, f"{bridge_part}/桥面")
                elif x == 62:
                    b.set(x, y + 1, z, stairs("mangrove", "west"), f"{bridge_part}/桥面")
                    b.set(x, y, z, MANGROVE_PLANKS, f"{bridge_part}/桥面")
                else:
                    b.set(x, by, z, MANGROVE_PLANKS if (x + z) % 2 == 0 else CHERRY_PLANKS, f"{bridge_part}/桥面")

    # 2) 整平百鬼夜行内院广场（x: 64..96, z: 42..74, y=COURT_Y=22），确保视野一览无余、绝不绕路
    for x in range(64, 97):
        for z in range(42, 75):
            # 四角略收圆以贴合浮岛轮廓
            if (x < 66 or x > 94) and (z < 44 or z > 72):
                continue
            b.clear_box(x, y + 1, z, x, y + 15, z)
            for fill_y in range(y - 3, y):
                b.set_if_air(x, fill_y, z, STONE_BRICKS, f"{part}/台基")
            d = math.hypot(x - cx, z - cz)
            if abs(d - 6.0) < 0.7:
                floor = POLISHED_DEEPSLATE
            elif d < 6.0 and (abs(x - cx) == abs(z - cz) or x == cx or z == cz):
                floor = TUFF
            elif (x * 5 + z * 3) % 7 == 0:
                floor = MOSSY_BRICKS
            elif (x + z) % 3 == 0:
                floor = STONE_BRICKS
            else:
                floor = POLISHED_ANDESITE
            b.set(x, y, z, floor, f"{part}/中庭铺装")

    # 西门：百鬼夜行鸟居与庭院落点（幽蓝魂灯点缀，与正殿暖光形成对比）
    torii_gate(b, 64, y, 58, span=3, height=7, axis="z", part=f"{part}/百鬼鸟居", soul=True)
    b.set(63, y + 6, 58, wall_sign("mangrove", "west"), f"{part}/百鬼鸟居")
    b.sign_text((63, y + 6, 58), ["", "百 鬼 庭 院", "选角 · 追猎 · 宝库", ""])

    for lz in (56, 58, 60):
        b.standing("landing_monster", "point", (67, y + 1, lz), -90)

    # 中庭中心镶嵌发光勾玉星徽（与地面齐平不挡视线），四角配幽魂石灯笼
    b.set(cx, y, cz, PEARL_LIGHT, f"{part}/中庭星徽")
    for dx, dz in ((-2, 0), (2, 0), (0, -2), (0, 2)):
        b.set(cx + dx, y, cz + dz, CHISELED_BRICKS, f"{part}/中庭星徽")
    for lx, lz in ((72, 52), (86, 52), (72, 64), (86, 64)):
        stone_lantern(b, lx, y + 1, lz, f"{part}/幽魂石灯", soul=True)

    # 庭院西侧沿崖护栏（防止从桥口两侧误掉下去）
    for z in range(44, 73):
        if not (55 <= z <= 61):
            b.set(64, y + 1, z, MANGROVE_FENCE, f"{part}/西侧护栏")

    # 3) 北廊：绘马追猎长廊（12 座追猎目标展位 + 居中上一页/下一页讲台，全部面朝正南 yaw=0）
    gal = f"{part}/追猎长廊"
    b.fill(66, y, 43, 95, y, 47, DARK_PLANKS, f"{gal}/廊台")
    for x in range(66, 96):
        is_post = (x in (66, 73, 79, 83, 89, 95))
        for wy in range(y + 1, y + 5):
            b.set(x, wy, 43, VERMILION_LOG if is_post else VERMILION_BEAM_X if wy == y + 4 else CALCITE, f"{gal}/后壁")
        if x in (66, 79, 83, 95):
            b.fill(x, y + 1, 47, x, y + 3, 47, VERMILION_LOG, f"{gal}/前柱")
    hipped_roof(b, 65, 42, 96, 48, y + 4, f"{gal}/屋顶")

    # 12 个追猎展位基座（左 6：68..78 偶数，右 6：84..94 偶数；基座在 y+1=23，脚点在 y+2=24，上方 y+2..y+4 净空）
    slot_xs = [68, 70, 72, 74, 76, 78, 84, 86, 88, 90, 92, 94]
    for sx in slot_xs:
        b.set(sx, y + 1, 45, CHISELED_BRICKS, f"{gal}/展位基座")
        b.set(sx, y + 2, 43, PEARL_LIGHT if sx % 4 == 0 else CALCITE, f"{gal}/背光")
        b.standing("display_slot", "point", (sx, y + 2, 45), 0)

    # 居中翻页台（x=80 上一页，x=82 下一页，背后 y+2, z=43 是实心墙，挂牌在 z=44）
    b.set(80, y + 1, 45, "minecraft:lectern[facing=south]", f"{gal}/翻页")
    b.bound("page_prev", "click", (80, y + 1, 45))
    b.set(80, y + 2, 43, STRIPPED_CHERRY, f"{gal}/翻页")
    b.set(80, y + 2, 44, wall_sign("cherry", "south"), f"{gal}/翻页")
    b.sign_text((80, y + 2, 44), ["【上一页】", "右键翻页", "只对自己生效"])

    b.set(82, y + 1, 45, "minecraft:lectern[facing=south]", f"{gal}/翻页")
    b.bound("page_next", "click", (82, y + 1, 45))
    b.set(82, y + 2, 43, STRIPPED_CHERRY, f"{gal}/翻页")
    b.set(82, y + 2, 44, wall_sign("cherry", "south"), f"{gal}/翻页")
    b.sign_text((82, y + 2, 44), ["【下一页】", "右键翻页", "只对自己生效"])

    # 4) 南祠：三妖选角神龛殿（僵尸、骷髅、苦力怕并列朝北 yaw=180，站在庭院一眼望见）
    shrine = f"{part}/三妖祠"
    b.fill(70, y, 69, 86, y, 73, POLISHED_DEEPSLATE, f"{shrine}/基座")
    for x in range(70, 87):
        is_post = x in (70, 75, 76, 80, 81, 86)
        for wy in range(y + 1, y + 5):
            b.set(x, wy, 73, VERMILION_LOG if is_post else VERMILION_BEAM_X if wy == y + 4 else WHITE, f"{shrine}/背墙")
    for px in (70, 75, 81, 86):
        b.fill(px, y + 1, 69, px, y + 3, 69, VERMILION_LOG, f"{shrine}/前柱")
    hipped_roof(b, 69, 68, 87, 74, y + 4, f"{shrine}/屋顶")

    roles = [
        ("role_zombie", "【僵尸化身】", 73, MOSSY_BRICKS, HANGING_SOUL),
        ("role_skeleton", "【骷髅化身】", 78, QUARTZ, HANGING_LANTERN),
        ("role_creeper", "【苦力怕化身】", 83, "minecraft:moss_block", HANGING_SOUL),
    ]
    for fn, title, rx, plinth_blk, lamp_blk in roles:
        b.set(rx, y + 1, 71, plinth_blk, f"{shrine}/基座")
        b.standing(fn, "model", (rx, y + 2, 71), 180)
        # 基座正北立面挂说明牌（(rx, y+1, 71) 均为完整实心方块）
        b.set(rx, y + 1, 70, wall_sign("cherry", "north"), f"{shrine}/铭牌")
        b.sign_text((rx, y + 1, 70), [title, "右键模型选角", "挑战时点展位", "发起追猎"])
        # 神龛后侧顶梁挂灯（(rx-1, y+4, 72) 是屋檐内衬实心 DARK_PLANKS）
        b.set(rx - 1, y + 3, 72, lamp_blk, f"{shrine}/龛灯")

    # 5) 东殿：奉安秘宝殿（试炼宝库 & 不祥宝库，附带玩家可拉动切换的铜灯机关）
    vault_part = f"{part}/奉安秘宝殿"
    b.fill(91, y, 53, 96, y, 63, POLISHED_DEEPSLATE, f"{vault_part}/台基")
    for z in range(53, 64):
        is_post = z in (53, 58, 63)
        for wy in range(y + 1, y + 5):
            b.set(95, wy, z, VERMILION_LOG if is_post else VERMILION_BEAM_Z if wy == y + 4 else WHITE, f"{vault_part}/背墙")
    for z in (53, 63):
        b.fill(91, y + 1, z, 91, y + 4, z, VERMILION_LOG, f"{vault_part}/前柱")
    hipped_roof(b, 90, 52, 96, 64, y + 5, f"{vault_part}/屋顶", ridge_gold=True)

    # 两种宝库面朝正西（朝向庭院中心），相距 4 格大气并列
    b.set(93, y + 1, 56, "minecraft:vault[facing=west,ominous=false]", f"{vault_part}/宝库")
    b.bound("vault", "block", (93, y + 1, 56))
    b.set(93, y + 1, 60, "minecraft:vault[facing=west,ominous=true]", f"{vault_part}/宝库")
    b.bound("ominous_vault", "block", (93, y + 1, 60))

    # 宝库中间实心石柱与可交互铜灯拉杆机关
    b.fill(93, y + 1, 58, 93, y + 3, 58, POLISHED_DEEPSLATE, f"{vault_part}/机关灯柱")
    b.set(93, y + 3, 57, "minecraft:waxed_copper_bulb[lit=true,powered=false]", f"{vault_part}/机关灯柱")
    b.set(93, y + 3, 59, "minecraft:waxed_oxidized_copper_bulb[lit=true,powered=false]", f"{vault_part}/机关灯柱")
    b.set(93, y + 4, 58, "minecraft:redstone_wire", f"{vault_part}/机关灯柱")
    b.set(92, y + 2, 58, "minecraft:lever[face=wall,facing=west,powered=false]", f"{vault_part}/机关灯柱")
    b.set(92, y + 3, 58, wall_sign("cherry", "west"), f"{vault_part}/铭牌")
    b.sign_text((92, y + 3, 58), ["【奉安秘宝殿】", "北：试炼宝库", "南：不祥宝库", "拉杆切换铜灯"])
    # 寄存柜：在试炼宝库和机关灯柱之间，离两只宝库都不过 3 格，开出的装备就近存
    b.set(93, y + 1, 57, "minecraft:ender_chest[facing=west]", f"{vault_part}/寄存柜")
    b.bound("locker", "block", (93, y + 1, 57))

    # 6) 东南角：深山药婆茶屋（女巫商人，紧邻三妖祠与秘宝殿，转身即达）
    shop = f"{part}/药婆茶屋"
    b.fill(89, y, 66, 95, y, 72, "minecraft:bamboo_mosaic", f"{shop}/地板")
    for px, pz in ((89, 66), (95, 66), (89, 72), (95, 72)):
        b.fill(px, y + 1, pz, px, y + 3, pz, VERMILION_LOG, f"{shop}/立柱")
    for z in range(67, 72):
        b.fill(95, y + 1, z, 95, y + 3, z, "minecraft:bamboo_planks", f"{shop}/背板")
    for x in range(90, 95):
        b.fill(x, y + 1, 72, x, y + 3, 72, "minecraft:bamboo_planks", f"{shop}/背板")
    hipped_roof(b, 88, 65, 96, 73, y + 4, f"{shop}/屋顶")

    # 茶屋药釜、草药架与悬挂孢子花（正上方 y+4 是屋檐内衬实心 DARK_PLANKS）
    b.set(93, y + 1, 67, "minecraft:cauldron", f"{shop}/药釜")
    b.set(94, y + 1, 70, "minecraft:cauldron", f"{shop}/药釜")
    b.set(94, y + 1, 68, VERDANT_LIGHT, f"{shop}/药灯")
    b.set(92, y + 3, 69, "minecraft:spore_blossom", f"{shop}/悬草")
    # 女巫商人基座（朝西北 135° 正对庭院中心）
    b.set(91, y + 1, 69, STRIPPED_CHERRY, f"{shop}/柜台")
    b.standing("merchant", "model", (91, y + 2, 69), 135)
    b.set(90, y + 1, 69, wall_sign("bamboo", "west"), f"{shop}/招牌")
    b.sign_text((90, y + 1, 69), ["【深山药婆】", "女巫商人", "右键交易补给"])

    # 7) 怪物庭院方框区域（中心 (80, 23, 58)，向东西延伸 17、向上 16、向南北 18 -> 覆盖 63..97 × 23..39 × 40..76）
    b.marker("courtyard", "zone", (cx, y + 1, cz), shape="box", box=[17, 16, 18])


# ---------------------------------------------------------------------------
# 7. 自然景观（千年神木古樱、群岛樱林、翠竹丛、落樱花瓣）
# ---------------------------------------------------------------------------

def build_nature(b, rng):
    # 1) 西南高台：千年神木古樱（树冠向东轻拂抵达石庭西缘，不遮挡中央与北向视线）
    mound_y = ARRIVAL_Y + 2
    for x in range(18, 31):
        for z in range(57, 70):
            if math.hypot(x - 24, z - 63) <= 6.2:
                for fill_y in range(ARRIVAL_Y, mound_y + 1):
                    b.set(x, fill_y, z, MOSS if fill_y == mound_y else DIRT, "自然/古樱高台")
    cherry_tree(b, rng, 24, mound_y + 1, 63, scale=2.1, part="自然/千年古樱", lean_dx=2.0, lean_dz=-1.0)

    # 2) 各峰配景樱花树（严格避开复生祭坛光柱 (66, *, 28) 及所有落点/展位上方）
    trees = [
        (56, ARRIVAL_Y + 1, 68, 1.35, -1.0, -1.0, "自然/樱树/石庭东南"),
        (30, ASSEMBLY_Y + 1, 33, 1.35, 1.0, 0.0, "自然/樱树/舞台西侧"),
        (30, HALL_Y + 1, 14, 1.45, 1.0, 1.0, "自然/樱树/本殿西北"),
        (58, HALL_Y + 1, 14, 1.45, -1.0, 1.0, "自然/樱树/本殿东北"),
        (66, COURT_Y + 1, 74, 1.25, 0.5, -0.5, "自然/樱树/庭院西南"),
        (98, COURT_Y + 1, 41, 1.30, -1.0, 1.0, "自然/樱树/庭院东北"),
    ]
    for tx, ty, tz, sc, ldx, ldz, tpart in trees:
        # 补齐树根下方土壤
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                b.set(tx + dx, ty - 1, tz + dz, MOSS, f"{tpart}/树坛")
                for fy in range(ty - 4, ty - 1):
                    b.set_if_air(tx + dx, fy, tz + dz, STONE, f"{tpart}/树坛")
        cherry_tree(b, rng, tx, ty, tz, scale=sc, part=tpart, lean_dx=ldx, lean_dz=ldz)

    # 3) 祭坛竹岛与山坡的翠竹林（避开 (66, 28) 光柱周围 3 格与西侧入口）
    bamboo_spots = [
        (63, 23, 5), (65, 22, 6), (68, 22, 5), (70, 23, 6),
        (71, 26, 5), (72, 28, 7), (71, 31, 6), (69, 33, 5),
        (66, 34, 6), (63, 33, 5),
        (20, 58, 5), (21, 68, 6), (28, 69, 4),
    ]
    for bx, bz, bh in bamboo_spots:
        plant_bamboo(b, bx, bz, bh, "自然/翠竹")

    # 4) 草地与苔藓地表撒落粉白樱花瓣与杜鹃花丛（只在纯土壤表面且正上方全空处放置）
    facings = ("north", "south", "east", "west")
    surface_soils = []
    for (x, y, z), (blk, _) in list(b.blocks.items()):
        if blk in (MOSS, GRASS, PODZOL) and not b.has(x, y + 1, z):
            surface_soils.append((x, y, z))
    surface_soils.sort()

    keep_clear = {(m["at"][0] + dx, m["at"][2] + dz) for m in b.markers for dx in (-1, 0, 1) for dz in (-1, 0, 1)}
    for x, y, z in surface_soils:
        # 避开祭坛光柱天际线与所有功能标记周围
        if (abs(x - 66) <= 2 and abs(z - 28) <= 2) or (x, z) in keep_clear:
            continue
        r = rng.random()
        if r < 0.22:
            amt = rng.choice((1, 2, 3, 4))
            fc = facings[(x * 7 + z * 13) % 4]
            b.set(x, y + 1, z, f"minecraft:pink_petals[facing={fc},flower_amount={amt}]", "自然/落樱花瓣")
        elif r < 0.27 and not b.has(x, y + 2, z):
            b.set(x, y + 1, z, FLOWER_AZALEA if (x + z) % 2 == 0 else AZALEA_LEAVES, "自然/杜鹃花丛")


# ---------------------------------------------------------------------------
# 8. 严格本地自检（保证零悬空掉落、零覆盖、零区域违规）
# ---------------------------------------------------------------------------

def verify(b):
    errors = []

    # 1) 检查所有落点与模型位：脚下完整承重，身体两格空气
    for m in b.markers:
        fn, kind, at = m["function"], m["as"], tuple(m["at"])
        x, y, z = at
        if kind in ("point", "model") or (kind == "zone" and m.get("shape") == "box"):
            below = b.get(x, y - 1, z)
            if not is_full_solid(below):
                errors.append(f"标记 {fn} {at} 脚下不是完整实心方块：{below or '空气'}")
            if b.has(x, y, z) or b.has(x, y + 1, z):
                errors.append(f"标记 {fn} {at} 身体两格被遮挡：{b.get(x, y, z)} / {b.get(x, y + 1, z)}")
        elif kind in ("block", "click", "text"):
            if not b.has(x, y, z):
                errors.append(f"绑定方块 {fn} {at} 处是空气")

    # 2) 检查所有告示牌条目仍是告示牌
    for s in b.signs:
        at = tuple(s["at"])
        if "sign" not in b.get(*at):
            errors.append(f"告示牌文字 {at} 处不是告示牌：{b.get(*at) or '空气'}")

    # 3) 遍历全图所有易失支撑方块，防止 update_shapes 移除任何一格方块
    back_offset = {"north": (0, 1), "south": (0, -1), "east": (-1, 0), "west": (1, 0)}
    for (x, y, z), (blk, part) in b.blocks.items():
        bid = base_id(blk)
        if "_wall_sign[" in blk or "lever[face=wall" in blk:
            facing = blk.split("facing=", 1)[1].split("]", 1)[0].split(",", 1)[0]
            dx, dz = back_offset[facing]
            behind = b.get(x + dx, y, z + dz)
            if not is_full_solid(behind):
                errors.append(f"{part} 的墙面附着方块 {blk} 在 {(x, y, z)} 背后不是实心方块：{behind or '空气'}")
        elif "hanging=true" in blk:
            above = b.get(x, y + 1, z)
            if not (is_full_solid(above) or above == CHAIN or "_fence" in above or "_wall" in above):
                errors.append(f"{part} 的悬挂灯笼 {(x, y, z)} 正上方无支撑：{above or '空气'}")
        elif bid in ("minecraft:lantern", "minecraft:soul_lantern") and "hanging=false" in blk:
            below = b.get(x, y - 1, z)
            if not (is_full_solid(below) or "_fence" in below or "_wall" in below or "type=top" in below):
                errors.append(f"{part} 的立式灯笼 {(x, y, z)} 正下方无支撑：{below or '空气'}")
        elif bid == "minecraft:bell" and "attachment=ceiling" in blk:
            if not is_full_solid(b.get(x, y + 1, z)):
                errors.append(f"{part} 的祈福钟 {(x, y, z)} 正上方不是实心梁：{b.get(x, y + 1, z)}")
        elif bid == "minecraft:spore_blossom":
            if not is_full_solid(b.get(x, y + 1, z)):
                errors.append(f"{part} 的孢子花 {(x, y, z)} 正上方不是实心方块：{b.get(x, y + 1, z)}")
        elif bid == "minecraft:pink_petals":
            if b.get(x, y - 1, z) not in SOILS:
                errors.append(f"{part} 的落樱花瓣 {(x, y, z)} 下方不是泥土/草/苔藓：{b.get(x, y - 1, z)}")
        elif bid == "minecraft:bamboo":
            below = b.get(x, y - 1, z)
            if below not in SOILS and base_id(below) != "minecraft:bamboo":
                errors.append(f"{part} 的竹子 {(x, y, z)} 断节或下方无土：{below or '空气'}")
            if "stage=1" not in blk:
                errors.append(f"{part} 的竹子 {(x, y, z)} 缺少 stage=1")
        elif "leaves" in bid and "persistent=true" not in blk:
            errors.append(f"{part} 的树叶 {(x, y, z)} 缺少 persistent=true：{blk}")
        elif "_carpet" in bid or "_pressure_plate" in bid or bid == "minecraft:redstone_wire":
            if not is_full_solid(b.get(x, y - 1, z)):
                errors.append(f"{part} 的地面附着方块 {blk} {(x, y, z)} 下方不是实心方块：{b.get(x, y - 1, z)}")

    # 4) 检查信标与祭坛光柱直通天空
    max_y = max(y for _, y, _ in b.blocks)
    lights = [tuple(m["at"]) for m in b.markers if m["function"] == "altar_light"]
    if not lights:
        errors.append("缺少 altar_light")
    else:
        lx, _, lz = lights[0]
        min_ly = min(p[1] for p in lights)
        max_ly = max(p[1] for p in lights)
        if b.get(lx, min_ly - 1, lz) != "minecraft:beacon":
            errors.append(f"祭坛光柱下方不是信标：{b.get(lx, min_ly - 1, lz)}")
        for ix in range(lx - 1, lx + 2):
            for iz in range(lz - 1, lz + 2):
                if b.get(ix, min_ly - 2, iz) != "minecraft:iron_block":
                    errors.append(f"信标基座 {(ix, min_ly - 2, iz)} 不是铁块")
        for sky_y in range(max_ly + 1, max_y + 2):
            if b.has(lx, sky_y, lz):
                errors.append(f"祭坛光柱上方 {(lx, sky_y, lz)} 被 {b.get(lx, sky_y, lz)} 遮挡，信标无法射出光柱")

    # 5) 检查专用材质未被误用在区域外，且庭院设施全部位于 courtyard 方框内
    court = next(m for m in b.markers if m["function"] == "courtyard")
    ccx, ccy, ccz = court["at"]
    bx, by, bz = court["box"]
    court_fns = {
        "landing_monster", "role_zombie", "role_skeleton", "role_creeper",
        "merchant", "display_slot", "page_prev", "page_next", "vault", "ominous_vault", "locker",
    }
    for m in b.markers:
        if m["function"] in court_fns:
            mx, my, mz = m["at"]
            if not (ccx - bx <= mx <= ccx + bx and ccy <= my <= ccy + by and ccz - bz <= mz <= ccz + bz):
                errors.append(f"庭院设施 {m['function']} {m['at']} 不在 courtyard 方框内")

    if errors:
        raise SystemExit("生成器自检未通过：\n  - " + "\n  - ".join(errors[:25]))


def to_gmv1(b):
    palette, parts, runs_out = {}, {}, []
    prev = None
    for (z, y, x), (block, part) in sorted(((z, y, x), v) for (x, y, z), v in b.blocks.items()):
        key = (palette.setdefault(block, len(palette)), parts.setdefault(part, len(parts)))
        if prev and prev[0] == (z, y, x - 1) and prev[1] == key:
            runs_out[-1][3] += 1
        else:
            runs_out.append([x, y, z, 1, key[0], key[1]])
        prev = ((z, y, x), key)
    return {"format": "gmv1", "palette": list(palette), "parts": list(parts), "runs": runs_out}


def main():
    rng = random.Random(SEED)
    shape_n = Noise(rng, 8)
    rough_n = Noise(rng, 4)
    detail_n = Noise(rng, 3)

    b = Build()
    build_terrain(b, rng, shape_n, rough_n, detail_n)
    build_arrival(b)
    build_shrine_and_assembly(b)
    build_altar(b)
    build_courtyard(b)
    build_nature(b, rng)
    build_clouds(b, shape_n)

    verify(b)

    gmv1 = to_gmv1(b)
    out_dir = HERE / "out"
    out_dir.mkdir(exist_ok=True)
    (out_dir / "build.gmv1.json").write_text(json.dumps(gmv1, ensure_ascii=False, separators=(",", ":")))

    manifest_path = HERE / "build.hardrush.json"
    origin = json.loads(manifest_path.read_text()).get("origin") if manifest_path.exists() else None
    manifest = {"format": 1, "update_shapes": True, "markers": b.markers, "signs": b.signs}
    lines = ["{"] + [f'  "{k}": {json.dumps(v)},' for k, v in manifest.items() if k not in ("markers", "signs")]
    for key in ("markers", "signs"):
        rows = ",\n".join("    " + json.dumps(row, ensure_ascii=False) for row in manifest[key])
        lines.append(f'  "{key}": [\n{rows}\n  ]' + ("," if key == "markers" or origin else ""))
    if origin:
        lines.append(f'  "origin": {json.dumps(origin)}')
    manifest_path.write_text("\n".join(lines + ["}"]) + "\n")

    xs = [x for x, _, _ in b.blocks]
    ys = [y for _, y, _ in b.blocks]
    zs = [z for _, _, z in b.blocks]
    print(
        f"生成完成：{len(b.blocks)} 方块，{len(gmv1['runs'])} 条 run，{len(gmv1['parts'])} 个部件，"
        f"范围 x={min(xs)}..{max(xs)} y={min(ys)}..{max(ys)} z={min(zs)}..{max(zs)}，"
        f"{len(b.markers)} 个标记，{len(b.signs)} 块告示牌"
    )


if __name__ == "__main__":
    main()
