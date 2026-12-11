package dev.rushorrot.core.lobby.plan;

import java.util.*;
import java.util.regex.Pattern;

/**
 * The header of a {@code .rorlobby} pack ({@code pack.json} without its plan). Nullable fields are reported by {@link #problems};
 * {@code look} null reads as {@link PackLook#NONE}.
 */
public record PackManifest(int format, String id, String name, PackCredits credits, int version, String created,
                           String modVersion, int dataVersion, Box bounds, PackLook look) {
    public static final int FORMAT = 1;
    public static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");
    public static final int MAX_NAME = 64, MAX_AUTHORS = 32;
    /** In code points, like {@link #MAX_NAME}. */
    public static final int MAX_AUTHOR_LENGTH = 32;
    /** Far beyond any real lineage; keeps a stranger's pack from carrying a version the next publish overflows. */
    public static final int MAX_VERSION = 1_000_000;
    public static final String EXTENSION = ".rorlobby";
    /** Vanilla's world limits: {@code Level.MAX_LEVEL_SIZE} horizontally, {@code DimensionType.MIN_Y..MAX_Y} vertically. */
    public static final int MAX_HORIZONTAL_COORDINATE = 30_000_000, MIN_Y = -2032, MAX_Y = 2031;

    public PackManifest {
        if (credits == null) credits = PackCredits.EMPTY;
        if (look == null) look = PackLook.NONE;
    }

    /** Reasons to refuse this pack, in Chinese; empty when acceptable. */
    public List<String> problems(int maxHorizontalSize, int serverDataVersion) {
        var problems = new ArrayList<String>();
        if (format != FORMAT) problems.add("无法识别的大厅包格式 " + format + "，本模组只认识格式 " + FORMAT);
        if (id == null || !ID.matcher(id).matches())
            problems.add("大厅包 id 不合法：" + id + "，只能用 1–32 个小写字母、数字、下划线或连字符");
        if (name == null || name.isBlank()) problems.add("大厅包缺少名称");
        else if (codePoints(name) > MAX_NAME) problems.add("大厅包名称太长，最多 " + MAX_NAME + " 个字");
        if (credits.size() > MAX_AUTHORS) problems.add("署名太多：作者和共同作者合计最多 " + MAX_AUTHORS + " 位，现在 " + credits.size() + " 位");
        for (var credit : credits.all()) {
            if (credit == null || credit.name().isBlank()) problems.add("署名的名字不能是空的");
            else if (codePoints(credit.name()) > MAX_AUTHOR_LENGTH) problems.add("署名的名字太长，最多 " + MAX_AUTHOR_LENGTH + " 个字：" + credit.name());
            else if (credit.account() != null && !Credit.isAccount(credit.account()))
                problems.add("署名“" + credit.name() + "”的玩家名不合法：" + credit.account() + "，不能有空白，最多 " + Credit.MAX_ACCOUNT_LENGTH + " 个字");
        }
        if (version < 1) problems.add("大厅包版本号必须从 1 开始，现在是 " + version);
        else if (version > MAX_VERSION) problems.add("大厅包版本号太大：最多 " + MAX_VERSION + "，现在是 " + version);
        problems.addAll(look.problems());
        if (dataVersion > serverDataVersion)
            problems.add("大厅包来自更新的游戏版本（数据版本 " + dataVersion + "），本服务端是 " + serverDataVersion + "，请先升级服务端");
        if (bounds == null) problems.add("大厅包缺少范围");
        else if (!inWorld(bounds))
            problems.add("大厅范围 " + shown(bounds.min()) + " 到 " + shown(bounds.max()) + " 超出了世界范围（水平 ±" + MAX_HORIZONTAL_COORDINATE
                    + "，高度 " + MIN_Y + "–" + MAX_Y + "）");
        else if (bounds.sizeX() > maxHorizontalSize || bounds.sizeZ() > maxHorizontalSize)
            problems.add("大厅范围 " + bounds.sizeX() + "×" + bounds.sizeZ() + " 超过了本服务端的水平上限 " + maxHorizontalSize + "×" + maxHorizontalSize);
        return List.copyOf(problems);
    }

    /** Whether every block of {@code box} is a block a world can hold. */
    public static boolean inWorld(Box box) {
        return Math.abs((long) box.min().x()) <= MAX_HORIZONTAL_COORDINATE && Math.abs((long) box.max().x()) <= MAX_HORIZONTAL_COORDINATE
                && Math.abs((long) box.min().z()) <= MAX_HORIZONTAL_COORDINATE && Math.abs((long) box.max().z()) <= MAX_HORIZONTAL_COORDINATE
                && box.min().y() >= MIN_Y && box.max().y() <= MAX_Y;
    }

    private static int codePoints(String s) { return s.codePointCount(0, s.length()); }

    private static String shown(Cell c) { return c.x() + " " + c.y() + " " + c.z(); }

    public String fileName() { return id + "-v" + version + EXTENSION; }
}
