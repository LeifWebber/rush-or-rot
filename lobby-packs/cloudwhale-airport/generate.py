#!/usr/bin/env python3
"""云鲸空港。甲板 y=10，北侧云鲸号，西侧货运庭院。所有坐标均为 genMC 坐标。"""

import json
import math
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from genmc import manifest_text

DECK = 10
SPRUCE = "stripped_spruce_log"
WOOD = "spruce_planks"
COPPER = "waxed_cut_copper"
GREEN = "waxed_oxidized_cut_copper"
PATINA = "waxed_weathered_cut_copper"
BRASS = "yellow_terracotta"
IVORY = "smooth_sandstone"
BLUE = "light_blue_concrete"
PAD = "amethyst_block"


class Build:
    def __init__(self):
        self.cells = {}
        self.markers = []
        self.signs = []

    def put(self, part, x, y, z, state):
        self.cells[x, y, z] = ("minecraft:" + state, part)

    def box(self, part, x0, y0, z0, x1, y1, z1, state):
        for x in range(x0, x1 + 1):
            for y in range(y0, y1 + 1):
                for z in range(z0, z1 + 1):
                    self.put(part, x, y, z, state)

    def line(self, part, start, end, state):
        steps = max(abs(b - a) for a, b in zip(start, end))
        for i in range(steps + 1):
            pos = [round(a + (b - a) * i / max(1, steps)) for a, b in zip(start, end)]
            self.put(part, *pos, state)

    def marker(self, fn, kind, x, y, z, **more):
        self.markers.append({"function": fn, "as": kind, "at": [x, y, z], **more})

    def sign(self, part, x, y, z, facing, lines=(), fn=None, kind="click"):
        self.put(part, x, y, z, f"birch_wall_sign[facing={facing}]")
        if lines:
            self.signs.append({"at": [x, y, z], "front": lines, "back": []})
        if fn:
            self.marker(fn, kind, x, y, z)

    def export(self):
        palette, parts, runs = {}, {}, []
        for (x, y, z), (state, part) in sorted(self.cells.items(), key=lambda cell: cell[0][::-1]):
            key = [palette.setdefault(state, len(palette)), parts.setdefault(part, len(parts))]
            if runs and runs[-1][0] + runs[-1][3] == x and runs[-1][1:3] == [y, z] and runs[-1][4:] == key:
                runs[-1][3] += 1
            else:
                runs.append([x, y, z, 1, *key])
        out = HERE / "out"
        out.mkdir(exist_ok=True)
        (out / "build.gmv1.json").write_text(
            json.dumps(
                {"format": "gmv1", "palette": list(palette), "parts": list(parts), "runs": runs},
                ensure_ascii=False,
                separators=(",", ":"),
            ),
            encoding="utf-8",
        )
        manifest = {
            "format": 1,
            "update_shapes": True,
            "markers": self.markers,
            "signs": self.signs,
            "origin": [min(p[i] for p in self.cells) for i in range(3)],
        }
        (HERE / "build.hardrush.json").write_text(manifest_text(manifest), encoding="utf-8")
        print(f"{len(self.cells)} 方块，{len(parts)} 个部件，{len(self.markers)} 个功能位")


def whale(b):
    # x, 中心高度、横半径、竖半径。前额丰满，尾柄稍微上扬。
    stations = [
        (12, 30, 1, 1),
        (18, 29, 2, 2),
        (25, 27, 3, 3),
        (33, 26, 5, 5),
        (42, 26, 7, 7),
        (52, 26, 8.5, 8),
        (59, 26, 8.5, 8.5),
        (65, 26, 7.7, 8),
        (70, 26, 5.8, 6.4),
        (73, 26, 3.6, 4.2),
        (75, 26, 1, 1.5),
    ]
    mid_z = 15
    envelope = {}
    for left, right in zip(stations, stations[1:]):
        for x in range(left[0], right[0] + 1):
            t = (x - left[0]) / (right[0] - left[0])
            cy, rz, ry = [a + (c - a) * t for a, c in zip(left[1:], right[1:])]
            for y in range(math.ceil(cy - ry), math.floor(cy + ry) + 1):
                height = (y - cy) / ry
                width = math.floor(rz * math.sqrt(max(0, 1 - height**2)))
                for dz in range(-width, width + 1):
                    belly = height < -0.26 + 0.1 * math.sin((x - 10) / 7)
                    if belly:
                        state = "white_terracotta" if x >= 49 and (x - 2 * y) % 9 == 0 else "calcite"
                    elif height > 0.67:
                        state = "light_blue_wool"
                    else:
                        state = "cyan_wool"
                    if x in (28, 39, 49) and not belly:
                        state = PATINA if height < 0.82 else GREEN
                    envelope[x, y, mid_z + dz] = state
    # Hollow skin; the ropes and cabin hang from its underside.
    for (x, y, z), state in envelope.items():
        if any(
            (x + dx, y + dy, z + dz) not in envelope
            for dx, dy, dz in ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1))
        ):
            b.put("云鲸号/气囊/鲸皮与腹纹", x, y, z, state)
    for side in (-1, 1):
        # Two swept horizontal flukes, narrow at the tips. Paired pectorals dip towards the gangway.
        for d in range(14):
            cx = 15 - round(0.55 * d)
            y = 30 + round((d / 13) ** 2 * 3)
            width = round(1 + 3.4 * math.sin(math.pi * d / 13))
            for x in range(cx - width, cx + width + 1):
                b.put(
                    "云鲸号/气囊/双叶鲸尾",
                    x,
                    y,
                    mid_z + side * d,
                    "light_blue_wool" if x == cx - width else "cyan_wool",
                )
        for d in range(10):
            cx = 50 - round(0.8 * d)
            width = round(3.3 * (1 - d / 10))
            for x in range(cx - width, cx + width + 1):
                b.put(
                    "云鲸号/气囊/胸鳍",
                    x,
                    24 - round(0.36 * d),
                    mid_z + side * (6 + d),
                    "prismarine_bricks" if x == cx + width else "cyan_wool",
                )
        # Recessed porthole eyes with a brass rim and a small lantern reflection.
        for x, y, state in [
            (62, 27, BRASS),
            (63, 27, "ochre_froglight"),
            (64, 27, BRASS),
            (61, 26, BRASS),
            (62, 26, "black_concrete"),
            (63, 26, "black_concrete"),
            (64, 26, BRASS),
            (62, 25, BRASS),
            (63, 25, BRASS),
        ]:
            z = mid_z + side * max(abs(k - mid_z) for k in range(30) if (x, y, k) in envelope)
            b.put("云鲸号/气囊/舷窗鲸眼", x, y, z, state)
    # A slightly upturned seam on the broad nose reads as a mouth from the pier.
    for x in range(65, 76):
        y = 24 if x < 71 else 25
        offsets = [z - mid_z for bx, by, z in envelope if bx == x and by == y]
        for dz in (min(offsets), max(offsets)):
            b.put("云鲸号/气囊/吻线", x, y, mid_z + dz, "dark_prismarine")
    for x in range(37, 47):
        for y in range(31, 32 + round(4 * (1 - abs(x - 40) / 7))):
            b.put("云鲸号/气囊/背鳍", x, y, mid_z, "light_blue_wool")


def pontoon(b):
    floor = set()
    for x in range(3, 73):
        for z in range(26, 59):
            # Three joined pontoons of unequal length. Chamfer the four exposed corners of each hull.
            for x0, z0, x1, z1 in ((3, 29, 31, 58), (25, 26, 59, 54), (55, 28, 72, 48)):
                if x0 <= x <= x1 and z0 <= z <= z1 and min(x - x0, x1 - x) + min(z - z0, z1 - z) >= 3:
                    floor.add((x, z))
                    break
    for x, z in sorted(floor):
        near_edge = any((x + dx, z + dz) not in floor for dx, dz in [(1, 0), (-1, 0), (0, 1), (0, -1)])
        deck = "stripped_dark_oak_log[axis=z]" if x % 9 == 0 else WOOD
        if near_edge:
            deck = COPPER
        b.put("码头/拼板与舷边", x, DECK, z, deck)
        b.put("码头/浮箱", x, 9, z, GREEN if near_edge else SPRUCE)
        # Stepped-in underside: no ledges below the deck outside the railing.
        if not near_edge:
            b.put("码头/浮箱", x, 8, z, PATINA if x % 8 == 0 else "dark_oak_planks")
            if all((x + dx, z + dz) in floor for dx, dz in [(2, 0), (-2, 0), (0, 2), (0, -2)]):
                b.put("码头/浮箱", x, 7, z, "dark_oak_planks")
        if near_edge and not (z == 26 and 47 <= x <= 53):
            b.put("码头/舷栏", x, 11, z, "spruce_fence")
            if (x + z) % 9 == 0:
                b.put("码头/系缆桩", x, 11, z, SPRUCE)
                b.put("码头/系缆桩", x, 12, z, "lantern")


def gondola(b):
    part = "云鲸号/吊舱"
    for x in range(33, 69):
        half = min(4, (x - 32) // 2, (69 - x) // 2)
        for z in range(15 - half, 16 + half):
            b.put(part + "/栎木船壳", x, 10, z, "dark_oak_planks" if abs(z - 15) == half else "birch_planks")
            if half > 1 and abs(z - 15) < half:
                b.put(part + "/龙骨", x, 9, z, SPRUCE)
            if (abs(z - 15) == half or x in (33, 68)) and not (47 <= x <= 53 and z == 19):
                b.put(part + "/黄铜栏杆", x, 11, z, "dark_oak_fence")
    for x in (38, 55, 63):
        for side in (-1, 1):
            z = 15 + 4 * side
            # Direct verticals reach the actual lower shell even at the tapered stern.
            mount = min(y for bx, y, bz in b.cells if bx == x and bz == z and y >= 17)
            b.box(part + "/吊索", x, 11, z, x, mount - 1, z, "dark_oak_fence")
            b.put(part + "/吊索", x, mount, z, COPPER)
            b.put(part + "/绞盘", x, 12, 15 + 4 * side, COPPER)
    for x in (57, 63):
        for z in (12, 18):
            b.box(part + "/领航室", x, 11, z, x, 14, z, "dark_oak_log")
    for z in (12, 18):
        b.box(part + "/领航室", 58, 12, z, 62, 13, z, "light_blue_stained_glass")
    for x in range(56, 65):
        for z in range(11, 20):
            b.put(part + "/领航室", x, 15 + int(13 <= z <= 17), z, PATINA)
    b.put(part + "/领航室", 62, 11, 15, "lectern[facing=west]")
    for z in (13, 17):
        b.put(part + "/领航室", 59, 11, z, "spruce_stairs[facing=east]")
    for x in (38, 42):
        b.put(part + "/长椅", x, 11, 13, "spruce_stairs[facing=north]")
        b.put(part + "/长椅", x + 1, 11, 13, "spruce_stairs[facing=north]")
    for x in range(47, 54):
        for z in range(19, 27):
            b.put("登船口/栈桥", x, 10, z, "birch_planks")
            if x in (47, 53):
                b.put("登船口/栈桥", x, 11, z, "spruce_fence")
    for x in (46, 54):
        b.box("登船口/缆柱", x, 11, 27, x, 13, 27, SPRUCE)
        b.put("登船口/缆柱", x, 14, 27, "lantern")


def departures(b):
    pavilion = "候船亭"
    for x in (36, 50):
        for z in (44, 51):
            b.box(pavilion + "/铸铁柱", x, 11, z, x, 16, z, GREEN)
            b.put(pavilion + "/铸铁柱", x, 11, z, "chiseled_tuff_bricks")
            b.put(pavilion + "/铸铁柱", x, 16, z, COPPER)
    # Barrel roof with arched copper rafters visible inside, two narrow skylights.
    for x in range(34, 53):
        for z in range(42, 54):
            h = 16 + min(3, (min(z - 42, 53 - z) + 1) // 2)
            state = GREEN if x in (34, 35, 42, 49, 51, 52) else PATINA
            if z in (46, 49) and x not in (34, 35, 42, 49, 51, 52):
                state = "light_blue_stained_glass"
            b.put(pavilion + "/拱顶天窗", x, h, z, state)
    for x in (36, 43, 50):
        b.line(pavilion + "/横梁", (x, 16, 44), (x, 16, 51), "stripped_spruce_log[axis=z]")
        b.put(pavilion + "/横梁", x, 15, 47, "lantern[hanging=true]")
    b.box(pavilion + "/后墙", 36, 11, 51, 50, 14, 51, IVORY)
    b.box(pavilion + "/后墙", 39, 13, 51, 47, 14, 51, "light_blue_stained_glass")
    for fn, x, label in [("rules", 38, "乘船须知"), ("history", 48, "历次航程")]:
        b.put(pavilion + "/柜台", x, 11, 49, "lectern[facing=north]")
        b.marker(fn, "click", x, 11, 49)
        b.sign(pavilion + "/柜台", x, 13, 50, "north", [label])
    for fn, x in (("status", 43), ("credits", 45)):
        b.sign(pavilion + "/时刻表", x, 12, 50, "north", fn=fn, kind="text")
    for x, z in ((42, 40), (44, 41), (46, 40), (48, 41)):
        b.marker("landing_central", "point", x, 11, z, yaw=-160)
    for x in range(45, 56):
        for z in range(28, 36):
            if min(x - 45, 55 - x) + min(z - 28, 35 - z) >= 2:
                b.put("登船口/蓝色候船坪", x, 10, z, BLUE)
    b.marker("assembly", "zone", 50, 10, 32, shape="flood", materials=["minecraft:" + BLUE])
    b.sign("登船口/缆柱", 46, 12, 28, "south", ["云鲸号", "蓝坪候船", "入坪即准备"])
    for x in (44, 56):
        for z in range(29, 35):
            b.put("登船口/嵌铜导灯", x, 10, z, "ochre_froglight" if z in (29, 34) else COPPER)
    for z in range(36, 40):
        b.put("登船口/地面箭头", 50, 10, z, "birch_planks")
    for x in (49, 51):
        b.put("登船口/地面箭头", x, 10, 37, "birch_planks")
    # A circular signal bed with an unobstructed optical axis down to the beacon.
    for x in range(60, 69):
        for z in range(30, 39):
            d = (x - 64) ** 2 + (z - 34) ** 2
            if d <= 16:
                state = PAD if d <= 6 else ("chiseled_quartz_block" if d <= 10 else COPPER)
                b.put("信号台/复生灯盘", x, 10, z, state)
    b.box("信号台/灯座", 63, 8, 33, 65, 8, 35, "iron_block")
    b.put("信号台/灯座", 64, 9, 34, "beacon")
    b.put("信号台/灯座", 64, 10, 34, "tinted_glass")
    b.marker("altar_light", "block", 64, 10, 34)
    b.marker("altar_pad", "zone", 64, 10, 35, shape="flood", materials=["minecraft:" + PAD])
    # Three side by side, so monsters summoned together do not stand in one another.
    for x in (61, 63, 65):
        b.marker("landing_altar", "point", x, 11, 38, yaw=180)
    b.put("信号台/路牌", 68, 11, 38, SPRUCE)
    b.sign("信号台/路牌", 68, 11, 39, "south", ["复生信号台", "踏上紫晶灯盘"])


def cargo(b):
    yard = "货运庭院"
    b.marker("courtyard", "zone", 17, 11, 43, shape="box", box=[14, 12, 14])
    for z in (40, 43, 46):
        b.marker("landing_monster", "point", 26, 11, z, yaw=90)
    # Continuous manifest counter. Targets are seen from the aisle facing north.
    b.box(yard + "/运单长柜", 4, 11, 32, 30, 11, 32, "dark_oak_planks")
    for x in range(6, 29, 2):
        b.put(yard + "/运单长柜", x, 11, 32, "chiseled_quartz_block")
        b.marker("display_slot", "point", x, 12, 32, yaw=0)
    for x, fn, label in ((4, "page_prev", "← 上一页"), (30, "page_next", "下一页 →")):
        b.sign(yard + "/运单长柜", x, 11, 33, "south", [label, "追猎运单"], fn)
    # The freight shed has a cream-and-vermilion scalloped awning facing the target counter.
    for x in range(5, 31):
        for z in range(48, 56):
            y = 15 + min(3, (z - 48 + 1) // 2)
            stripe = "orange_terracotta" if ((x - 5) // 3) % 2 else "smooth_sandstone"
            b.put(yard + "/雨棚", x, y, z, stripe if z != 55 else COPPER)
            if z == 48:
                b.put(
                    yard + "/雨棚",
                    x,
                    14,
                    z,
                    "red_sandstone_slab[type=top]" if ((x - 5) // 3) % 2 else "smooth_sandstone_slab[type=top]",
                )
    for x in (6, 12, 18, 24, 29):
        b.box(yard + "/仓房桁架", x, 11, 54, x, 18, 54, SPRUCE)
        b.box(yard + "/仓房桁架", x, 15, 49, x, 15, 54, "stripped_spruce_log[axis=z]")
        b.put(yard + "/仓房桁架", x, 14, 50, "lantern[hanging=true]")
    b.box(yard + "/仓房背墙", 6, 11, 55, 29, 17, 55, "spruce_planks")
    for x, fn, name, accent in [
        (8, "role_zombie", "僵尸", "mossy_stone_bricks"),
        (14, "role_skeleton", "骷髅", "bone_block"),
        (20, "role_creeper", "苦力怕", "chiseled_sandstone"),
        (26, "merchant", "女巫商人", "purple_terracotta"),
    ]:
        part = yard + "/装卸口/" + name
        b.box(part, x - 1, 11, 51, x + 1, 11, 52, accent)
        b.box(part, x - 1, 12, 54, x + 1, 15, 54, "dark_oak_planks")
        b.put(part, x, 14, 54, accent)
        b.marker(fn, "model", x, 12, 51, yaw=180)
        b.sign(part, x, 11, 50, "north", [name])
    for fn, z, ominous in (("vault", 39, "false"), ("ominous_vault", 44, "true")):
        part = yard + "/海关/" + fn
        b.box(part, 5, 11, z - 1, 6, 11, z + 1, "polished_tuff")
        b.put(part, 6, 12, z, "vault[facing=east,ominous=" + ominous + "]")
        b.marker(fn, "block", 6, 12, z)
    # 寄存柜：两座宝库台座之间的地上，离两只宝库都不过 4 格
    b.put(yard + "/海关/寄存柜", 6, 11, 41, "ender_chest[facing=east]")
    b.marker("locker", "block", 6, 11, 41)
    # A portal frame announces the active courtyard boundary; all paths between facilities stay inside.
    for z in (37, 47):
        b.box(yard + "/海关门架", 31, 11, z, 31, 15, z, GREEN)
        b.put(yard + "/海关门架", 31, 11, z, "chiseled_tuff_bricks")
    b.box(yard + "/海关门架", 31, 16, 37, 31, 16, 47, "stripped_dark_oak_log[axis=z]")
    for z in (38, 46):
        b.put(yard + "/海关门架", 31, 15, z, "lantern[hanging=true]")


def freight_details(b):
    part = "货运庭院/仓房背墙"
    # Bays are visible from the arrival hall and from outside the port.
    for x in (6, 12, 18, 24, 29):
        b.box(part, x, 11, 56, x, 17, 56, SPRUCE)
        b.put(part, x, 17, 56, COPPER)
    for x in (8, 14, 20, 26):
        b.box(part, x, 14, 55, x + 2, 15, 55, "light_blue_stained_glass")
        b.box(part, x, 13, 56, x + 2, 13, 56, "spruce_slab[type=top]")
        b.box(part, x, 16, 56, x + 2, 16, 56, "dark_oak_log[axis=x]")
    # Through door from the main aisle onto the promenade behind the shed.
    for x in (16, 17):
        for y in range(11, 15):
            for z in (55, 56):
                b.cells.pop((x, y, z), None)
    # Stowed freight: solid strapped bales so nothing opens an inventory in the lobby.
    for x, z, w, h, l in (
        (9, 46, 3, 2, 2),
        (7, 47, 2, 3, 2),
        (27, 53, 2, 2, 2),
        (57, 43, 3, 2, 3),
        (59, 46, 2, 3, 2),
        (34, 32, 3, 2, 2),
    ):
        part = f"货运/捆包/{x}-{z}"
        for dx in range(w):
            for dy in range(h):
                for dz in range(l):
                    state = "stripped_oak_log[axis=x]" if dx != 1 else PATINA
                    b.put(part, x + dx, 11 + dy, z + dz, state)
    for x in (8, 28):
        b.box("货运庭院/运单灯架", x, 11, 30, x, 14, 30, SPRUCE)
        b.put("货运庭院/运单灯架", x, 15, 30, "lantern")
    for x, z in ((32, 41), (34, 41), (36, 41), (38, 41)):
        b.put("货运庭院/引道铆钉", x, 10, z, "chiseled_tuff_bricks")
    for x in (38, 48):
        for z in (46, 47):
            b.put("候船亭/候船长椅", x, 11, z, "spruce_stairs[facing=" + ("west" if x == 38 else "east") + "]")
    for x in (35, 51):
        b.box("候船亭/檐下吊架", x, 14, 52, x, 17, 52, SPRUCE)
    for x in range(37, 51):
        b.put("候船亭/窗台", x, 12, 52, "smooth_sandstone_slab[type=top]")


def clouds(b):
    # Overlapping lobes hug the shallow hull. Each bank has a broad, one-step return to the pier.
    banks = [
        ("南舷", [(8, 57, 7, 5), (15, 59, 8, 4), (22, 58, 6, 3), (26, 58, 7, 3)], (13, 58), (17, 58)),
        ("西北舷", [(6, 32, 5, 5), (12, 29, 8, 4), (19, 27, 6, 3), (24, 28, 5, 3)], (11, 29), (15, 29)),
        ("东舷", [(73, 34, 5, 4), (73, 39, 5, 5), (73, 44, 5, 4)], (72, 37), (72, 41)),
    ]
    for name, lobes, opening_a, opening_b in banks:
        part = "云海/" + name
        for cx, cz, rx, rz in lobes:
            for x in range(cx - rx, cx + rx + 1):
                for z in range(cz - rz, cz + rz + 1):
                    d = ((x - cx) / rx) ** 2 + ((z - cz) / rz) ** 2
                    if d > 1 or (x, 10, z) in b.cells:
                        continue
                    top = 7 + round(2 * (1 - d))
                    bottom = 7 - round(2 * (1 - d))
                    for y in range(bottom, top + 1):
                        state = "snow_block" if y >= 8 else ("white_wool" if y >= 7 else "light_gray_wool")
                        b.put(part, x, y, z, state)
        x0, z0 = opening_a
        x1, z1 = opening_b
        for x in range(x0, x1 + 1):
            for z in range(z0, z1 + 1):
                for y in (11, 12):
                    b.cells.pop((x, y, z), None)
                if x0 == x1:
                    b.put(part, x + 1, 9, z, "snow_block")
                else:
                    b.put(part, x, 9, z + (1 if name == "南舷" else -1), "snow_block")


def mast(b):
    # Lattice mast, semaphore vanes and a tapered windsock mark the starboard apron.
    part = "气象桅/格构塔"
    for x in (64, 68):
        for z in (43, 47):
            b.line(part, (x, 11, z), (66, 24, 45), GREEN)
            b.put(part, x, 11, z, "chiseled_tuff_bricks")
    for z in (44, 46):
        b.line(part, (65, 15, z), (67, 19, z), COPPER)
        b.line(part, (67, 15, z), (65, 19, z), COPPER)
    b.box(part, 66, 20, 45, 66, 26, 45, "dark_oak_fence")
    b.put(part, 66, 27, 45, "lantern")
    b.line("气象桅/风向袋", (66, 25, 45), (69, 25, 45), SPRUCE)
    for i in range(8):
        y = 25 - i // 4
        for dy in range(2 if i < 5 else 1):
            for dz in range(2 if i < 4 else 1):
                b.put("气象桅/风向袋", 69 + i, y + dy, 45 + dz, "white_wool" if (i // 2) % 2 else "orange_wool")


def check(b):
    assert all(min(pos) >= 0 for pos in b.cells), "genMC 不接受负坐标"

    def state(x, y, z):
        return b.cells.get((x, y, z), ("", ""))[0]

    for marker in b.markers:
        x, y, z = marker["at"]
        if marker["as"] in ("point", "model") or marker.get("shape") == "box":
            assert state(x, y - 1, z) and not state(x, y, z) and not state(x, y + 1, z), marker
        else:
            assert state(x, y, z), marker
        if marker["function"] == "altar_light":
            assert not any(bx == x and bz == z and by > y for bx, by, bz in b.cells)
    for sign in b.signs:
        assert "_sign[" in state(*sign["at"]), sign


def main():
    b = Build()
    pontoon(b)
    whale(b)
    gondola(b)
    departures(b)
    cargo(b)
    mast(b)
    freight_details(b)
    clouds(b)
    check(b)
    b.export()


if __name__ == "__main__":
    main()
