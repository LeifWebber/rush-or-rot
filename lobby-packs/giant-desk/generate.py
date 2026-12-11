#!/usr/bin/env python3
"""巨人书桌大厅包的生成器：建筑和功能位的唯一来源。

    python3 lobby-packs/giant-desk/generate.py

写出 out/build.gmv1.json（上传到 genMC）和 build.hardrush.json（建筑清单，origin 由 scripts/genmc.py export 填）。
只用标准库，随机种子固定，同样的生成器产出同样的文件。坐标 x 东、y 上、z 南。

设定：玩家被缩成虫子大小，营地是一张悬在虚空里的巨大书桌，桌沿就是悬崖（掉下去会被送回中央落点）。

布局：
  抵达区（正中）：摊开的线圈笔记本。纸页上落地，北边两座讲台是规则和战绩，再往北两张竖着的便利贴挂状态牌、署名牌。
    纸页上用铅笔画了两个箭头：向西指棋盘（怪物），向东指切割垫（准备）。
  怪物庭院（西）：国际象棋棋盘。东侧三个白棋底座是选角展位，怪物站上去当“棋子”；西侧两列黑兵底座是追猎目标展位；
    棋盘北边的棋钟两个按钮翻页，南边笔筒里是女巫的小摊，东南的棋子盒里放着两种宝库。
  集结区（东）：绿色切割垫，走上去就是“准备”。东北是鼠标和线。
  复生祭坛（东北角）：台灯的黄铜圆底座是祭坛踏板，底座中心嵌着和地面齐平的遮光玻璃，下面是信标；
    灯臂弯向南边，灯罩照着切割垫，不挡光柱。
  装饰：横在南边的大铅笔、西北的咖啡杯、北边一摞能顺梯子爬上去的书、尺子、橡皮、回形针、纸团、硬币、手机。
"""
import json
import math
import random
from pathlib import Path

HERE = Path(__file__).resolve().parent
SEED = 20261201
W, D = 128, 104          # 桌面东西宽、南北深
DESK_Y = 6               # 桌面顶层方块的 y；桌面上玩家的脚在 7
DESK_BOTTOM = 3          # 桌板最低一层（整栋建筑的最低处，掉出后按它算送回高度）
FEET = DESK_Y + 1

# 笔记本（抵达区）：封面比纸页大一圈，纸页两层，中间露出封面做书脊。
COVER = (44, 83, 40, 67)               # x0, x1, z0, z1，y = 7
LEFT_PAGE = (45, 62, 41, 66)           # 纸页 y = 7..8
RIGHT_PAGE = (65, 82, 41, 66)
PAGE_Y = FEET + 1                      # 纸页顶面方块 y = 8，脚在 9

# 棋盘（怪物庭院）：8×8 格、每格 4×4，外面一圈边框，底座再大一圈当台阶。
BOARD_X, BOARD_Z = 8, 38               # 第一格的西北角
BOARD_Y = FEET + 1                     # 棋盘顶面 y = 8，脚在 9
SQUARE = 4

# 切割垫（集结区）和台灯（祭坛）。
MAT = (90, 115, 44, 64)
LAMP = (110, 20)                       # 台灯底座圆心 (x, z)

ASSEMBLY_FLOOR = ["minecraft:green_concrete", "minecraft:lime_concrete"]   # 只用于切割垫
ALTAR_FLOOR = "minecraft:waxed_cut_copper"                                 # 只用于台灯底座的踏板

WHITE, BLACK = "minecraft:white_concrete", "minecraft:black_concrete"
PENCIL_GRAY = "minecraft:gray_concrete"


def stairs(kind, facing, half="bottom"):
    return f"minecraft:{kind}_stairs[facing={facing},half={half}]"


def wall_sign(facing, wood="oak"):
    return f"minecraft:{wood}_wall_sign[facing={facing}]"


def standing_sign(rotation, wood="oak"):
    return f"minecraft:{wood}_sign[rotation={rotation}]"


# 原版告示牌 rotation：0 南、4 西、8 北、12 东（文字朝向）。
FACE_EAST, FACE_SOUTH = 12, 0


class Build:
    def __init__(self):
        self.blocks = {}   # (x, y, z) -> (方块, 部件)
        self.markers = []
        self.signs = []
        self.checks = []   # 收尾时再核对一遍的功能位

    def set(self, x, y, z, block, part):
        if not (0 <= x < W and 0 <= z < D and y >= 0):
            raise ValueError(f"{part} 的 {block} 放到了范围外：{(x, y, z)}")
        self.blocks[(x, y, z)] = (block, part)

    def fill(self, x0, y0, z0, x1, y1, z1, block, part):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    self.set(x, y, z, block, part)

    def clear(self, x, y, z):
        self.blocks.pop((x, y, z), None)

    def block(self, x, y, z):
        return self.blocks.get((x, y, z), ("", ""))[0]

    def solid(self, x, y, z):
        return (x, y, z) in self.blocks

    def marker(self, function, kind, at, **extra):
        self.markers.append({"function": function, "as": kind, "at": list(at), **extra})

    def standing(self, function, kind, at, yaw):
        """落点、模型、展位：at 是脚所在的空气格。"""
        self.marker(function, kind, at, yaw=yaw)
        self.checks.append(("stand", function, tuple(at), None))

    def bound(self, function, kind, at, block_prefix):
        """方块、点击、文字：at 是方块本身。"""
        self.marker(function, kind, at)
        self.checks.append(("block", function, tuple(at), block_prefix))

    def text(self, at, front):
        self.signs.append({"at": list(at), "front": front, "back": []})
        self.checks.append(("block", "告示牌", tuple(at), "_sign"))

    def verify(self):
        """收尾核对：后建的东西可能盖掉功能位。"""
        problems = []
        for kind, function, (x, y, z), expect in self.checks:
            if kind == "stand":
                if not self.solid(x, y - 1, z) or self.solid(x, y, z) or self.solid(x, y + 1, z):
                    problems.append(f"{function} 在 {(x, y, z)} 站不住："
                                    f"脚下 {self.block(x, y - 1, z) or '空气'}，身体 {self.block(x, y, z) or '空气'}/"
                                    f"{self.block(x, y + 1, z) or '空气'}")
            else:
                actual = self.block(x, y, z)
                if expect not in actual:
                    problems.append(f"{function} 在 {(x, y, z)} 应当是 {expect}，实际是 {actual or '空气'}")
        if problems:
            raise SystemExit("功能位被盖掉或站不住：\n" + "\n".join(problems))


class Noise:
    """平滑的二维值噪声，0–1。"""

    def __init__(self, rng, cell):
        self.cell = cell
        n = (max(W, D) + 160) // cell + 3
        self.grid = [[rng.random() for _ in range(n)] for _ in range(n)]

    def at(self, x, z):
        fx, fz = x / self.cell, z / self.cell
        ix, iz = int(fx), int(fz)
        tx, tz = fx - ix, fz - iz
        tx, tz = tx * tx * (3 - 2 * tx), tz * tz * (3 - 2 * tz)
        g = self.grid
        top = g[ix][iz] * (1 - tx) + g[ix + 1][iz] * tx
        bottom = g[ix][iz + 1] * (1 - tx) + g[ix + 1][iz + 1] * tx
        return top * (1 - tz) + bottom * tz


def disc(cx, cz, r):
    """以 (cx, cz) 为圆心、半径 r 的圆盘里的格子。"""
    reach = int(math.ceil(r))
    for x in range(int(cx) - reach, int(cx) + reach + 1):
        for z in range(int(cz) - reach, int(cz) + reach + 1):
            if math.hypot(x - cx, z - cz) <= r:
                yield x, z


# ---------------------------------------------------------------- 桌面

def desk(b, grain):
    """桌板：四层厚，圆角。顶面是一条条东西向的木板，夹着顺纹的去皮原木，偶有深色木节。"""
    part = "书桌/桌板"
    corner = 5
    for x in range(W):
        for z in range(D):
            cx = min(max(x, corner), W - 1 - corner)
            cz = min(max(z, corner), D - 1 - corner)
            if math.hypot(x - cx, z - cz) > corner + 0.3:
                continue
            for y in range(DESK_BOTTOM, DESK_Y):
                b.set(x, y, z, "minecraft:oak_planks", part)
            plank = z // 6
            n = grain.at(x * 0.35 + plank * 9, z)
            if n > 0.62:
                top = "minecraft:stripped_oak_log[axis=x]"
            elif n < 0.16:
                top = "minecraft:stripped_spruce_log[axis=x]"
            else:
                top = "minecraft:oak_planks"
            edge = x in (0, W - 1) or z in (0, D - 1) or math.hypot(x - cx, z - cz) > corner - 0.7
            b.set(x, DESK_Y, z, "minecraft:stripped_oak_log[axis=x]" if edge else top, f"{part}/桌面")


# ---------------------------------------------------------------- 抵达区：笔记本

def notebook(b):
    part = "抵达区/笔记本"
    x0, x1, z0, z1 = COVER
    b.fill(x0, FEET, z0, x1, FEET, z1, "minecraft:blue_concrete", f"{part}/封面")
    for page in (LEFT_PAGE, RIGHT_PAGE):
        px0, px1, pz0, pz1 = page
        b.fill(px0, FEET, pz0, px1, PAGE_Y, pz1, WHITE, f"{part}/纸页")
        for z in range(pz0 + 2, pz1, 4):                        # 浅蓝横线
            b.fill(px0, PAGE_Y, z, px1, PAGE_Y, z, "minecraft:light_blue_concrete", f"{part}/横线")
        margin = px0 + 3
        b.fill(margin, PAGE_Y, pz0, margin, PAGE_Y, pz1, "minecraft:red_concrete", f"{part}/页边线")
    # 线圈：书脊上一排低矮的铁链环，环与环之间能跨过书脊，沿书脊走也能从环下钻过去。
    for z in range(42, 66, 4):
        b.set(LEFT_PAGE[1], PAGE_Y + 1, z, "minecraft:iron_chain[axis=y]", f"{part}/线圈")
        b.set(RIGHT_PAGE[0], PAGE_Y + 1, z, "minecraft:iron_chain[axis=y]", f"{part}/线圈")
        b.fill(LEFT_PAGE[1], PAGE_Y + 2, z, RIGHT_PAGE[0], PAGE_Y + 2, z, "minecraft:iron_chain[axis=x]", f"{part}/线圈")

    # 铅笔涂鸦：两个箭头指向两条动线，左页一张苦力怕脸，右页一个对勾。
    doodle = f"{part}/涂鸦"
    arrow_z = 53
    b.fill(48, PAGE_Y, arrow_z, 58, PAGE_Y, arrow_z, PENCIL_GRAY, doodle)
    for x, z in ((47, 53), (48, 52), (48, 54), (49, 51), (49, 55)):
        b.set(x, PAGE_Y, z, PENCIL_GRAY, doodle)
    b.fill(69, PAGE_Y, arrow_z, 79, PAGE_Y, arrow_z, PENCIL_GRAY, doodle)
    for x, z in ((80, 53), (79, 52), (79, 54), (78, 51), (78, 55)):
        b.set(x, PAGE_Y, z, PENCIL_GRAY, doodle)
    creeper = ["........", ".XX..XX.", ".XX..XX.", "...XX...", "..XXXX..", "..XXXX..", "..X..X..", "........"]
    for row, line in enumerate(creeper):
        for col, ch in enumerate(line):
            b.set(50 + col, PAGE_Y, 57 + row, "minecraft:black_concrete" if ch == "X" else "minecraft:green_terracotta",
                  doodle)
    tick = [(72, 60), (73, 61), (74, 62), (75, 61), (76, 60), (77, 59), (78, 58), (79, 57)]
    for x, z in tick:
        b.set(x, PAGE_Y, z, "minecraft:lime_terracotta", doodle)
        b.set(x, PAGE_Y, z + 1, "minecraft:lime_terracotta", doodle)
    # 右页角上贴着一张小便利贴。
    b.fill(76, PAGE_Y, 43, 80, PAGE_Y, 47, "minecraft:yellow_concrete", f"{part}/便利贴")

    # 讲台：规则、战绩，旁边插一块说明牌。
    for x, sign_x, function, title in ((58, 59, "rules", "规则"), (69, 68, "history", "战绩")):
        b.set(x, PAGE_Y + 1, 45, "minecraft:lectern[facing=south]", f"抵达区/{title}讲台")
        b.bound(function, "click", (x, PAGE_Y + 1, 45), "minecraft:lectern")
        b.set(sign_x, PAGE_Y + 1, 45, standing_sign(FACE_SOUTH), f"抵达区/{title}讲台")
        b.text((sign_x, PAGE_Y + 1, 45), [title, "右键讲台翻阅"])

    # 中央落点：纸页正中，面朝北边的讲台和便利贴。
    for x in (60, 67):
        for z in (56, 59):
            b.standing("landing_central", "point", (x, PAGE_Y + 1, z), 180)

    # 笔记本北边竖着两张便利贴：状态牌、署名牌。
    for x0, color, function in ((56, "yellow", "status"), (67, "pink", "credits")):
        note = f"抵达区/便利贴/{'状态' if function == 'status' else '署名'}"
        b.fill(x0, FEET, 37, x0 + 4, FEET + 4, 37, f"minecraft:{color}_concrete", note)
        b.fill(x0, FEET + 4, 36, x0 + 4, FEET + 4, 36, f"minecraft:{color}_concrete", note)   # 卷起的上沿
        for x in (x0 + 1, x0 + 3):
            b.set(x, FEET + 2, 38, wall_sign("south", "birch"), note)
        b.bound(function, "text", (x0 + 1, FEET + 2, 38), "_sign")
        b.bound(function, "text", (x0 + 3, FEET + 2, 38), "_sign")


# ---------------------------------------------------------------- 怪物庭院：棋盘

def square_center(file, rank):
    """第 file 列（西→东）、第 rank 行（北→南）格子的中心方块（偏西北的那格）。"""
    return BOARD_X + file * SQUARE + 1, BOARD_Z + rank * SQUARE + 1


def piece_base(b, cx, y, cz, kind, part):
    """圆形棋子底座：中心一块，四面向内的楼梯。模型或展位站在中心上面。"""
    b.set(cx, y, cz, f"minecraft:{kind}", part)
    for dx, dz, facing in ((-1, 0, "east"), (1, 0, "west"), (0, -1, "south"), (0, 1, "north")):
        b.set(cx + dx, y, cz + dz, stairs(kind, facing), part)


def chess_piece(b, cx, y, cz, kind, height, crown, part):
    """装饰用的大棋子：3×3 圆座、细身、顶上王冠。"""
    block = f"minecraft:{kind}"
    for x, z in disc(cx, cz, 1.5):
        b.set(x, y, z, block, part)
    for x, z in disc(cx, cz, 1.0):
        b.set(x, y + 1, z, block, part)
    b.fill(cx, y + 2, cz, cx, y + height, cz, block, part)
    for x, z in disc(cx, cz, 1.0):
        b.set(x, y + height - 1, z, block, part)
    if crown == "cross":
        b.fill(cx, y + height + 1, cz, cx, y + height + 3, cz, block, part)
        b.set(cx - 1, y + height + 2, cz, block, part)
        b.set(cx + 1, y + height + 2, cz, block, part)
    else:
        for dx, dz in ((-1, 0), (1, 0), (0, -1), (0, 1)):
            b.set(cx + dx, y + height, cz + dz, block, part)
        b.set(cx, y + height + 1, cz, block, part)


def chessboard(b):
    part = "庭院/棋盘"
    bx1, bz1 = BOARD_X + 8 * SQUARE - 1, BOARD_Z + 8 * SQUARE - 1
    frame = "minecraft:mangrove_planks"
    b.fill(BOARD_X - 2, FEET, BOARD_Z - 2, bx1 + 2, FEET, bz1 + 2, frame, f"{part}/底座")
    b.fill(BOARD_X - 1, BOARD_Y, BOARD_Z - 1, bx1 + 1, BOARD_Y, bz1 + 1, frame, f"{part}/边框")
    for file in range(8):
        for rank in range(8):
            light = (file + rank) % 2 == 0
            x0, z0 = BOARD_X + file * SQUARE, BOARD_Z + rank * SQUARE
            b.fill(x0, BOARD_Y, z0, x0 + SQUARE - 1, BOARD_Y, z0 + SQUARE - 1,
                   "minecraft:birch_planks" if light else "minecraft:dark_oak_planks", f"{part}/格子")

    feet = BOARD_Y + 1
    # 选角展位：东边一列白棋底座，怪物站上去当棋子，面朝从笔记本走来的人。
    for rank, function, name in ((2, "role_zombie", "僵尸"), (4, "role_skeleton", "骷髅"), (6, "role_creeper", "苦力怕")):
        cx, cz = square_center(6, rank)
        cx += 1
        piece_base(b, cx, feet, cz, "polished_diorite", f"庭院/选角/{name}底座")
        b.standing(function, "model", (cx, feet + 1, cz), -90)
        b.set(cx + 3, feet, cz, standing_sign(FACE_EAST, "birch"), f"庭院/选角/{name}底座")
        b.text((cx + 3, feet, cz), [name, "右键模型选角", "挑战时右键", "西边黑兵追猎"])
    for z in (BOARD_Z + 13, BOARD_Z + 17, BOARD_Z + 21):
        b.standing("landing_monster", "point", (bx1 - 1, feet, z), 90)

    # 追猎目标展位：西边两列黑兵底座，16 个，面朝东边的怪物。
    for file in (0, 1):
        for rank in range(8):
            cx, cz = square_center(file, rank)
            piece_base(b, cx, feet, cz, "polished_blackstone", "庭院/目标展位/黑兵底座")
            b.standing("display_slot", "point", (cx, feet + 1, cz), -90)

    # 棋盘中间立几枚装饰大棋子。
    chess_piece(b, 22, feet, 49, "quartz_block", 7, "cross", "庭院/棋子/白王")
    chess_piece(b, 26, feet, 61, "polished_blackstone", 6, "crown", "庭院/棋子/黑后")
    chess_piece(b, 18, feet, 57, "quartz_block", 4, "crown", "庭院/棋子/白兵")


def chess_clock(b):
    """棋盘北边的棋钟：两个钟面，顶上两个按钮翻页。"""
    part = "庭院/棋钟"
    x0, x1, z0, z1 = 6, 16, 27, 30
    b.fill(x0, FEET, z0, x1, FEET + 4, z1, "minecraft:spruce_planks", f"{part}/钟身")
    b.fill(x0, FEET, z0, x1, FEET, z1, "minecraft:dark_oak_planks", f"{part}/钟身")
    b.fill(x0 + 1, FEET + 5, z0 + 1, x1 - 1, FEET + 5, z1 - 1, "minecraft:black_concrete", f"{part}/钟身")
    for cx, hand in ((8, (-1, 1)), (14, (1, 1))):   # 钟面：白底，两根指针指向不同的时刻
        b.fill(cx - 1, FEET + 1, z1, cx + 1, FEET + 3, z1, "minecraft:quartz_block", f"{part}/钟面")
        b.set(cx, FEET + 2, z1, BLACK, f"{part}/钟面")
        b.set(cx + hand[0], FEET + 2 + hand[1], z1, BLACK, f"{part}/钟面")
    for cx, function, label in ((9, "page_prev", "上一页"), (13, "page_next", "下一页")):
        b.set(cx, FEET + 6, 28, "minecraft:red_concrete", f"{part}/按钮")
        b.set(cx, FEET + 6, 29, "minecraft:red_concrete", f"{part}/按钮")
        b.bound(function, "click", (cx, FEET + 6, 29), "minecraft:red_concrete")
        b.set(cx, FEET, z1 + 1, wall_sign("south", "dark_oak"), f"{part}/说明")
        # 钟面下沿：告示牌挂在钟身最底一层。
        b.text((cx, FEET, z1 + 1), [label, "右键钟顶的", "红色按钮翻页", "只对自己生效"])
    b.set(11, FEET + 2, z1 + 1, wall_sign("south", "dark_oak"), f"{part}/说明")
    b.text((11, FEET + 2, z1 + 1), ["追猎目标", "在棋盘西边", "两列黑兵上"])


def pen_holder(b):
    """笔筒：女巫的小摊。北面开一个门洞，里面是炼药锅和女巫；后面插着铅笔和钢笔。"""
    part = "庭院/笔筒"
    cx, cz, outer, inner, top = 14, 80, 5.6, 4.4, FEET + 13
    wall = "minecraft:cyan_concrete"
    for x, z in disc(cx, cz, outer):
        b.set(x, FEET, z, wall, f"{part}/筒底")
        if math.hypot(x - cx, z - cz) > inner:
            b.fill(x, FEET + 1, z, x, top, z, wall, f"{part}/筒壁")
            for y in (FEET + 9, FEET + 10):
                b.set(x, y, z, "minecraft:white_concrete", f"{part}/花纹")
    for x in range(cx - 2, cx + 3):            # 门洞
        for z in range(cz - 6, cz - 3):
            for y in range(FEET + 1, FEET + 6):
                b.clear(x, y, z)
    b.fill(cx - 2, FEET + 6, cz - 5, cx + 2, FEET + 6, cz - 5, "minecraft:white_concrete", f"{part}/门楣")
    # 门洞北边的告示牌挂在门边的筒壁上。
    sx = cx - 3
    sz = min(z for (x, y, z) in b.blocks if x == sx and y == FEET + 3 and b.blocks[(x, y, z)][1].startswith(part))
    b.set(sx, FEET + 3, sz - 1, wall_sign("north", "dark_oak"), f"{part}/说明")
    b.text((sx, FEET + 3, sz - 1), ["女巫商人", "右键交易"])

    b.standing("merchant", "model", (cx, FEET + 1, cz - 1), 180)
    b.set(cx - 2, FEET + 1, cz + 1, "minecraft:cauldron", f"{part}/摊位")
    b.set(cx + 2, FEET + 1, cz + 1, "minecraft:lantern", f"{part}/摊位")
    # 插在笔筒后部的笔：铅笔（黄身灰芯）、蓝钢笔、红钢笔，都直立在筒底上。
    pens = ((cx - 2, cz + 3, "minecraft:yellow_concrete", "minecraft:pink_concrete", 22),
            (cx, cz + 3, "minecraft:blue_concrete", "minecraft:light_blue_concrete", 25),
            (cx + 2, cz + 3, "minecraft:red_concrete", "minecraft:black_concrete", 20),
            (cx + 3, cz + 1, "minecraft:purple_concrete", "minecraft:white_concrete", 18))
    for x, z, body, cap, height in pens:
        b.fill(x, FEET + 1, z, x, FEET + height - 2, z, body, f"{part}/笔")
        b.fill(x, FEET + height - 1, z, x, FEET + height, z, cap, f"{part}/笔")


def piece_box(b):
    """棋子盒：一只铺着红丝绒的浅木盒，盖子竖在南边；两种宝库放在丝绒上，盒里散着吃掉的棋子。"""
    part = "庭院/棋子盒"
    x0, x1, z0, z1 = 26, 38, 75, 82
    b.fill(x0, FEET, z0, x1, FEET, z1, "minecraft:dark_oak_planks", f"{part}/盒沿")
    b.fill(x0 + 1, DESK_Y, z0 + 1, x1 - 1, DESK_Y, z1 - 1, "minecraft:red_wool", f"{part}/丝绒")
    for x in range(x0 + 1, x1):
        for z in range(z0 + 1, z1):
            b.clear(x, FEET, z)
    b.fill(x0, FEET, z1 + 1, x1, FEET + 7, z1 + 1, "minecraft:dark_oak_planks", f"{part}/盒盖")
    b.fill(x0 + 1, FEET + 1, z1, x1 - 1, FEET + 6, z1, "minecraft:red_wool", f"{part}/盒盖")
    b.set(30, FEET, 78, "minecraft:vault[facing=north,ominous=false]", f"{part}/宝库")
    b.set(34, FEET, 78, "minecraft:vault[facing=north,ominous=true]", f"{part}/宝库")
    b.bound("vault", "block", (30, FEET, 78), "minecraft:vault[facing=north,ominous=false")
    b.bound("ominous_vault", "block", (34, FEET, 78), "minecraft:vault[facing=north,ominous=true")
    # 寄存柜：两只宝库中间，离两边各 2 格
    b.set(32, FEET, 78, "minecraft:ender_chest[facing=north]", f"{part}/寄存柜")
    b.bound("locker", "block", (32, FEET, 78), "minecraft:ender_chest")
    for x, z, kind in ((28, 80, "quartz_block"), (36, 80, "polished_blackstone"), (32, 80, "polished_blackstone")):
        b.fill(x, FEET, z, x, FEET + 1, z, f"minecraft:{kind}", f"{part}/吃掉的棋子")
    b.set(37, FEET, 77, "minecraft:polished_blackstone_slab[type=bottom]", f"{part}/吃掉的棋子")


def courtyard_zone(b):
    # 方框：x 3..43、z 26..88，从桌面脚高起向上 20 格。笔记本封面从 x 44 起，不进庭院。
    b.marker("courtyard", "zone", (23, FEET, 57), shape="box", box=[20, 20, 31])


# ---------------------------------------------------------------- 集结区：切割垫

def cutting_mat(b):
    part = "集结区/切割垫"
    x0, x1, z0, z1 = MAT
    for x in range(x0, x1 + 1):
        for z in range(z0, z1 + 1):
            line = (x - x0) % 5 == 0 or (z - z0) % 5 == 0
            b.set(x, FEET, z, ASSEMBLY_FLOOR[1] if line else ASSEMBLY_FLOOR[0], part)
    b.marker("assembly", "zone", ((x0 + x1) // 2 + 1, FEET, (z0 + z1) // 2 + 1), shape="flood",
             materials=ASSEMBLY_FLOOR)


def mouse(b):
    """鼠标：椭球体，前面是左右键和滚轮，线从前端弯弯曲曲地拖到桌子北沿。"""
    part = "装饰/鼠标"
    cx, cz, rx, rz, h = 120, 36, 4.5, 6.5, 5
    for x in range(int(cx - rx) - 1, int(cx + rx) + 2):
        for z in range(int(cz - rz) - 1, int(cz + rz) + 2):
            d = ((x - cx) / rx) ** 2 + ((z - cz) / rz) ** 2
            if d > 1:
                continue
            height = max(1, round(h * math.sqrt(1 - d) ** 0.7))
            for y in range(FEET, FEET + height):
                b.set(x, y, z, "minecraft:black_concrete", part)
            front = z < cz - 1
            top = "minecraft:gray_concrete" if front and x != cx else "minecraft:black_concrete"
            b.set(x, FEET + height - 1, z, top, part)
    wheel = max(y for (x, y, z) in b.blocks if x == cx and z == cz - 3 and b.blocks[(x, y, z)][1] == part)
    for z in (cz - 4, cz - 3):
        b.set(cx, wheel + 1, z, "minecraft:red_concrete", f"{part}/滚轮")
    cable = "minecraft:gray_wool"
    x = cx
    for z in range(int(cz - rz), -1, -1):
        bend = round(3 * math.sin(z / 5))
        for xx in range(min(x, cx + bend), max(x, cx + bend) + 1):
            if not b.solid(xx, FEET, z):
                b.set(xx, FEET, z, cable, "装饰/鼠标线")
        x = cx + bend


# ---------------------------------------------------------------- 祭坛：台灯

def line3(a, c, step=0.25):
    """两点之间的格子（含端点）。"""
    (ax, ay, az), (cx, cy, cz) = a, c
    n = max(1, int(math.dist(a, c) / step))
    seen = []
    for i in range(n + 1):
        t = i / n
        p = (round(ax + (cx - ax) * t), round(ay + (cy - ay) * t), round(az + (cz - az) * t))
        if p not in seen:
            seen.append(p)
    return seen


def desk_lamp(b):
    part = "祭坛/台灯"
    lx, lz = LAMP
    brass = "minecraft:waxed_copper_block"
    # 信标和它下面 3×3 的铁块嵌在桌板里，遮光玻璃和底座踏板齐平，正上方是天空。
    b.fill(lx - 1, DESK_Y - 1, lz - 1, lx + 1, DESK_Y - 1, lz + 1, "minecraft:iron_block", f"{part}/信标")
    b.set(lx, DESK_Y, lz, "minecraft:beacon", f"{part}/信标")
    for x, z in disc(lx, lz, 6.4):
        r = math.hypot(x - lx, z - lz)
        b.set(x, FEET, z, ALTAR_FLOOR if r <= 5.0 else brass, f"{part}/底座")
    b.set(lx, FEET, lz, "minecraft:tinted_glass", f"{part}/光柱")
    b.bound("altar_light", "block", (lx, FEET, lz), "minecraft:tinted_glass")
    b.marker("altar_pad", "zone", (lx - 2, FEET, lz), shape="flood", materials=[ALTAR_FLOOR])
    b.set(lx - 4, FEET + 1, lz - 4, "minecraft:lever[face=floor,facing=south,powered=false]", f"{part}/开关")

    # 灯臂：从底座东南角斜向上，到肘部再斜向下伸到切割垫上方；灯罩在臂端，正下方是切割垫。
    joint = "minecraft:waxed_chiseled_copper"
    # 下臂向东北后仰，上臂从肘部探向西南，两段都避开信标正上方那一列。
    base, elbow, head = (lx + 4, FEET + 1, lz + 4), (lx + 5, FEET + 27, lz - 2), (102, FEET + 21, 50)
    for a, c in ((base, elbow), (elbow, head)):
        for x, y, z in line3(a, c):
            b.set(x, y, z, brass, f"{part}/灯臂")
    for x, y, z in (base, elbow):
        b.fill(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1, joint, f"{part}/关节")

    # 灯罩：开口朝下的红色圆锥壳，里面是灯泡。
    hx, hy, hz = head
    shade = "minecraft:red_concrete"
    rows = [(1, 1.2), (0, 2.2), (-1, 3.0), (-2, 3.8), (-3, 4.6)]
    for dy, r in rows:
        for x, z in disc(hx, hz, r):
            if dy == 0 or math.hypot(x - hx, z - hz) > r - 1.2:
                b.set(x, hy + dy, z, shade, f"{part}/灯罩")
    b.fill(hx - 1, hy - 1, hz - 1, hx + 1, hy - 1, hz + 1, "minecraft:ochre_froglight", f"{part}/灯泡")
    b.fill(hx, hy - 2, hz, hx, hy - 2, hz, "minecraft:ochre_froglight", f"{part}/灯泡")

    for dz in (-2, 0, 2):
        b.standing("landing_altar", "point", (lx - 9, FEET, lz + dz), -90)


# ---------------------------------------------------------------- 装饰

def pencil(b):
    """横在桌子南边的大铅笔：笔芯、削尖的木头、黄色六棱笔杆、金属箍、粉色橡皮头。"""
    part = "装饰/铅笔"
    cy, cz, r = FEET + 2, 94, 2.6
    x0, x1 = 40, 104
    for x in range(x0, x1 + 1):
        t = x - x0
        if t < 3:
            radius, outer, core = 0.6 + 0.4 * t, "minecraft:black_concrete", "minecraft:black_concrete"
        elif t < 10:
            radius, outer, core = 1.0 + (r - 1.0) * (t - 3) / 7, "minecraft:birch_planks", "minecraft:black_concrete"
        elif x <= x1 - 10:
            radius, outer, core = r, "minecraft:yellow_concrete", "minecraft:black_concrete"
        elif x <= x1 - 6:
            radius, outer, core = r, "minecraft:iron_block" if x % 2 else "minecraft:light_gray_concrete", "minecraft:iron_block"
        else:
            radius, outer, core = r - 0.2, "minecraft:pink_concrete", "minecraft:pink_concrete"
        for dy in range(-3, 4):
            for dz in range(-3, 4):
                d = max(abs(dy), abs(dz)) * 0.55 + min(abs(dy), abs(dz)) * 0.55   # 近似六棱
                if d > radius or cy + dy < FEET:
                    continue
                block = core if d < 0.6 else outer
                if outer == "minecraft:yellow_concrete" and abs(dz) == 2 and abs(dy) <= 1:
                    block = "minecraft:orange_concrete"      # 棱线
                b.set(x, cy + dy, cz + dz, block, part)


def coffee_mug(b):
    part = "装饰/咖啡杯"
    cx, cz, outer, inner, top = 21, 13, 6.6, 5.4, FEET + 12
    for x, z in disc(cx, cz, outer):
        r = math.hypot(x - cx, z - cz)
        for y in range(FEET, top + 1):
            if r > inner or y < top - 2:
                block = "minecraft:red_concrete" if FEET + 4 <= y <= FEET + 5 else "minecraft:white_concrete"
                b.set(x, y, z, block if r > inner else "minecraft:brown_concrete", f"{part}/杯身")
        if r <= inner:
            b.set(x, top - 2, z, "minecraft:brown_concrete", f"{part}/咖啡")
    for z in range(cz - 1, cz + 2):          # 杯把：东边一个竖着的环
        for y in range(FEET + 3, FEET + 10):
            b.set(cx + 9, y, z, "minecraft:white_concrete", f"{part}/杯把")
        for x in range(cx + 7, cx + 9):
            b.set(x, FEET + 3, z, "minecraft:white_concrete", f"{part}/杯把")
            b.set(x, FEET + 9, z, "minecraft:white_concrete", f"{part}/杯把")
    for x, z in disc(36, 18, 4.6):           # 杯底在桌上留下的咖啡渍
        if math.hypot(x - 36, z - 18) > 3.6 and not b.solid(x, FEET, z):
            b.set(x, DESK_Y, z, "minecraft:brown_terracotta", f"{part}/咖啡渍")


def book(b, x0, x1, z0, z1, y0, cover, part):
    """一本三层厚的书：上下是封面，中间一层三面露出纸页，西面是书脊。"""
    for x in range(x0, x1 + 1):
        for z in range(z0, z1 + 1):
            b.set(x, y0, z, cover, part)
            b.set(x, y0 + 2, z, cover, part)
            edge = x == x1 or z in (z0, z1)
            b.set(x, y0 + 1, z, "minecraft:white_wool" if edge and x != x0 else cover, part)


def book_stack(b):
    """北边一摞书，南面挂着梯子，可以一路爬到顶上看全景。"""
    part = "装饰/书堆"
    specs = [(44, 71, 9, 30, "minecraft:red_terracotta"), (46, 69, 12, 30, "minecraft:blue_terracotta"),
             (45, 67, 11, 27, "minecraft:green_terracotta"), (49, 63, 14, 25, "minecraft:brown_terracotta")]
    y = FEET
    for i, (x0, x1, z0, z1, cover) in enumerate(specs):
        book(b, x0, x1, z0, z1, y, cover, f"{part}/第{i + 1}本")
        y += 3
    ladder = "minecraft:ladder[facing=south]"
    for y in range(FEET, FEET + 6):
        b.set(58, y, 31, ladder, f"{part}/梯子")
    for y in range(FEET + 6, FEET + 9):
        b.set(58, y, 28, ladder, f"{part}/梯子")
    for y in range(FEET + 9, FEET + 12):
        b.set(58, y, 26, ladder, f"{part}/梯子")
    # 书签丝带从第一本书里垂出来。
    b.fill(72, FEET, 20, 72, FEET + 1, 20, "minecraft:red_wool", f"{part}/书签")
    b.fill(73, FEET, 20, 74, FEET, 20, "minecraft:red_wool", f"{part}/书签")


def ruler(b):
    part = "装饰/尺子"
    x0, x1, z0, z1 = 74, 116, 2, 5
    for x in range(x0, x1 + 1):
        for z in range(z0, z1 + 1):
            mark = (x - x0) % 2 == 0 and z == z0 or (x - x0) % 10 == 0 and z <= z0 + 1
            b.set(x, FEET, z, "minecraft:black_stained_glass" if mark else "minecraft:light_blue_stained_glass", part)


def eraser(b):
    part = "装饰/橡皮"
    b.fill(86, FEET, 70, 95, FEET + 1, 75, "minecraft:blue_concrete", part)
    b.fill(86, FEET + 2, 70, 95, FEET + 3, 75, "minecraft:red_concrete", part)
    b.fill(96, FEET, 71, 96, FEET, 72, "minecraft:pink_concrete", "装饰/橡皮屑")
    b.set(98, FEET, 73, "minecraft:pink_concrete", "装饰/橡皮屑")


def paper_clip(b):
    """回形针：两个套在一起、一头开口的圆角长环，平躺在桌上。"""
    part = "装饰/回形针"
    loops = [(106, 124, 76, 82), (109, 121, 78, 80)]
    for i, (x0, x1, z0, z1) in enumerate(loops):
        for x in range(x0 + 1, x1):
            b.set(x, FEET, z0, "minecraft:iron_chain[axis=x]", part)
            if not (i == 1 and x > x1 - 4):            # 内环朝东开口
                b.set(x, FEET, z1, "minecraft:iron_chain[axis=x]", part)
        for z in range(z0 + 1, z1):
            b.set(x0, FEET, z, "minecraft:iron_chain[axis=z]", part)
            if i == 0:
                b.set(x1, FEET, z, "minecraft:iron_chain[axis=z]", part)


def paper_ball(b, rng):
    part = "装饰/纸团"
    cx, cy, cz, r = 14, FEET + 3, 96, 4.2
    for x in range(cx - 5, cx + 6):
        for y in range(FEET, cy + 6):
            for z in range(cz - 5, cz + 6):
                d = math.dist((x, y, z), (cx, cy, cz)) + rng.uniform(-0.5, 0.5)
                if d <= r and 0 <= z < D:
                    pick = rng.random()
                    block = ("minecraft:white_concrete" if pick < 0.55 else "minecraft:white_wool" if pick < 0.85
                             else "minecraft:light_blue_concrete")
                    b.set(x, y, z, block, part)


def coins(b):
    part = "装饰/硬币"
    for i, (cx, cz) in enumerate(((80, 84), (81, 83), (79, 82))):
        for x, z in disc(cx, cz, 2.6):
            b.set(x, FEET + i, z, "minecraft:gold_block", part)
    for x, z in disc(124, 60, 2.6):
        b.set(x, FEET, z, "minecraft:gold_block", part)


def phone(b):
    """东南角扣着一部手机：黑色机身、玻璃屏幕，顶上一条听筒、底部一个圆键。"""
    part = "装饰/手机"
    x0, x1, z0, z1 = 107, 119, 85, 100
    b.fill(x0, FEET, z0, x1, FEET, z1, "minecraft:black_concrete", part)
    b.fill(x0 + 1, FEET + 1, z0 + 2, x1 - 1, FEET + 1, z1 - 2, "minecraft:light_blue_stained_glass", f"{part}/屏幕")
    b.fill(x0 + 1, FEET + 1, z0 + 2, x1 - 1, FEET + 1, z0 + 2, "minecraft:black_stained_glass", f"{part}/屏幕")
    b.fill(111, FEET + 1, z0 + 1, 115, FEET + 1, z0 + 1, "minecraft:gray_concrete", f"{part}/听筒")
    b.set(113, FEET + 1, z1 - 1, "minecraft:gray_concrete", f"{part}/按键")


# ---------------------------------------------------------------- 输出

def runs(b):
    palette, parts, out = {}, {}, []
    previous = None
    for (z, y, x), (block, part) in sorted(((z, y, x), v) for (x, y, z), v in b.blocks.items()):
        key = (palette.setdefault(block, len(palette)), parts.setdefault(part, len(parts)))
        if previous and previous[0] == (z, y, x - 1) and previous[1] == key:
            out[-1][3] += 1
        else:
            out.append([x, y, z, 1, key[0], key[1]])
        previous = ((z, y, x), key)
    return {"format": "gmv1", "palette": list(palette), "parts": list(parts), "runs": out}


def check_exclusive(b):
    """集结区和祭坛踏板的地板材质别处不能用。"""
    for (x, y, z), (block, part) in b.blocks.items():
        if block in ASSEMBLY_FLOOR and not part.startswith("集结区"):
            raise SystemExit(f"{part} 用了集结区专用材质 {block}：{(x, y, z)}")
        if block == ALTAR_FLOOR and not part.startswith("祭坛"):
            raise SystemExit(f"{part} 用了祭坛专用材质 {block}：{(x, y, z)}")


def check_beam(b):
    """光柱：遮光玻璃正下方是信标，信标下面一层 3×3 铁块，玻璃上方直通天空。"""
    lx, lz = LAMP
    if b.block(lx, DESK_Y, lz) != "minecraft:beacon":
        raise SystemExit("遮光玻璃下面不是信标")
    if any(b.block(lx + dx, DESK_Y - 1, lz + dz) != "minecraft:iron_block" for dx in (-1, 0, 1) for dz in (-1, 0, 1)):
        raise SystemExit("信标下面不是 3×3 铁块")
    above = [(lx, y, lz) for (x, y, z) in b.blocks if x == lx and z == lz and y > FEET]
    if above:
        raise SystemExit(f"光柱被挡住：{above}")


def write_manifest(b):
    manifest_path = HERE / "build.hardrush.json"
    manifest = {"format": 1, "update_shapes": True, "markers": b.markers, "signs": b.signs}
    origin = json.loads(manifest_path.read_text()).get("origin") if manifest_path.exists() else None
    lines = ["{"] + [f'  "{k}": {json.dumps(v)},' for k, v in manifest.items() if k not in ("markers", "signs")]
    for key in ("markers", "signs"):
        rows = ",\n".join("    " + json.dumps(row, ensure_ascii=False) for row in manifest[key])
        lines.append(f'  "{key}": [\n{rows}\n  ]' + ("," if key == "markers" or origin else ""))
    if origin:      # 由 scripts/genmc.py export 填在末尾，重新生成时原样留着
        lines.append(f'  "origin": {json.dumps(origin)}')
    manifest_path.write_text("\n".join(lines + ["}"]) + "\n")


def main():
    rng = random.Random(SEED)
    grain = Noise(rng, 5)
    b = Build()
    desk(b, grain)
    notebook(b)
    chessboard(b)
    chess_clock(b)
    pen_holder(b)
    piece_box(b)
    courtyard_zone(b)
    cutting_mat(b)
    mouse(b)
    desk_lamp(b)
    pencil(b)
    coffee_mug(b)
    book_stack(b)
    ruler(b)
    eraser(b)
    paper_clip(b)
    paper_ball(b, rng)
    coins(b)
    phone(b)

    b.verify()
    check_exclusive(b)
    check_beam(b)
    gmv1 = runs(b)
    out = HERE / "out"
    out.mkdir(exist_ok=True)
    (out / "build.gmv1.json").write_text(json.dumps(gmv1, ensure_ascii=False, separators=(",", ":")))
    write_manifest(b)
    ys = [y for _, y, _ in b.blocks]
    print(f"方块 {len(b.blocks)}，高度 {min(ys)}–{max(ys)}，run {len(gmv1['runs'])}，"
          f"调色板 {len(gmv1['palette'])}，标记 {len(b.markers)}，告示牌 {len(b.signs)}")


if __name__ == "__main__":
    main()
