package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The biomes a lobby pack carries (issue 146): what {@code /fillbiome} painted in the draft, cell by cell. Minecraft
 * keeps biomes in cells of 4×4×4 blocks; this is a box of such cells in absolute cell coordinates (block coordinate
 * {@code >> 2}), covering whole chunks horizontally and the dimension's height. Cells run bottom layer first, then
 * rows along z, then x, and are stored as runs of one biome, so a lobby in a single biome is one run.
 *
 * @param palette biome ids, each used by at least one run
 * @param runs    pairs of (cell count, palette index), together exactly {@link #cells()} cells
 */
public record PackBiomes(int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ, List<String> palette, int[] runs) {
    /** Blocks per cell edge. */
    public static final int CELL = 4;
    public static final int MAX_PALETTE = 1024;
    /** A 512-block lobby reaches 132 cells a side once grown to whole chunks; overworld-type dimensions are 96 cells high. */
    public static final long MAX_CELLS = 4_000_000;
    /** The vanilla biome every lobby dimension is generated with. */
    public static final String DEFAULT_BIOME = "minecraft:plains";
    private static final Pattern BIOME_ID = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}");

    public PackBiomes {
        palette = List.copyOf(palette);
        runs = runs.clone();
    }

    @Override public int[] runs() { return runs.clone(); }

    /** Whether {@code id} is spelled like a biome id ({@code namespace:path}); whether it exists is a server's to say. */
    public static boolean validId(String id) { return id != null && BIOME_ID.matcher(id).matches(); }

    /**
     * One biome over the whole chunks {@code bounds} touches, for a dimension {@code height} blocks high from
     * {@code minY}: the box a pack captured over those bounds has, so painting it and capturing again gives it back.
     */
    public static PackBiomes covering(Box bounds, int minY, int height, String biome) {
        int chunkMinX = bounds.min().x() >> 4, chunkMinZ = bounds.min().z() >> 4;
        int sizeX = ((bounds.max().x() >> 4) - chunkMinX + 1) * (16 / CELL), sizeZ = ((bounds.max().z() >> 4) - chunkMinZ + 1) * (16 / CELL);
        int sizeY = height >> 2;
        return new PackBiomes(chunkMinX * (16 / CELL), minY >> 2, chunkMinZ * (16 / CELL), sizeX, sizeY, sizeZ, List.of(biome),
                new int[]{Math.toIntExact((long) sizeX * sizeY * sizeZ), 0});
    }

    public long cells() { return (long) sizeX * sizeY * sizeZ; }

    /** The one biome every cell has, if so. */
    public Optional<String> uniform() { return palette.size() == 1 ? Optional.of(palette.getFirst()) : Optional.empty(); }

    /**
     * Reasons to refuse these biomes in a pack whose blocks lie in {@code bounds}, in Chinese; empty when acceptable.
     * Whether a biome id exists is the installing server's to say: an unknown one becomes the default there.
     */
    public List<String> problems(Box bounds) {
        var problems = new ArrayList<String>();
        if (sizeX < 1 || sizeY < 1 || sizeZ < 1 || cells() > MAX_CELLS) {
            problems.add("群系范围大小不合法：" + sizeX + "×" + sizeY + "×" + sizeZ + " 格");
            return problems;
        }
        // Whole chunks under the pack's blocks, never beyond: installing loads exactly those.
        long minX = (long) originX * CELL, maxX = ((long) originX + sizeX) * CELL - 1, minZ = (long) originZ * CELL, maxZ = ((long) originZ + sizeZ) * CELL - 1;
        if (minX < chunkMin(bounds.min().x()) || maxX > chunkMax(bounds.max().x()) || minZ < chunkMin(bounds.min().z()) || maxZ > chunkMax(bounds.max().z()))
            problems.add("群系范围超出了大厅所在的区块");
        if ((long) originY * CELL < PackManifest.MIN_Y || ((long) originY + sizeY) * CELL - 1 > PackManifest.MAX_Y)
            problems.add("群系范围超出了世界高度");
        if (palette.isEmpty() || palette.size() > MAX_PALETTE) problems.add("群系种类数量不合法：" + palette.size());
        for (var id : palette) if (!validId(id)) { problems.add("群系 id 不合法：" + id); break; }
        if (palette.stream().distinct().count() != palette.size()) problems.add("群系列表里有重复项");
        if (runs.length == 0 || runs.length % 2 != 0) { problems.add("群系数据格式错误"); return problems; }
        long total = 0;
        var used = new boolean[Math.max(1, palette.size())];
        for (int i = 0; i < runs.length; i += 2) {
            if (runs[i] < 1 || runs[i + 1] < 0 || runs[i + 1] >= palette.size()) { problems.add("群系数据格式错误"); return problems; }
            total += runs[i];
            used[runs[i + 1]] = true;
        }
        if (total != cells()) problems.add("群系数据与范围大小不符");
        else for (boolean u : used) if (!u) { problems.add("群系列表里有没用到的项"); break; }
        return List.copyOf(problems);
    }

    private static long chunkMin(int block) { return (long) Math.floorDiv(block, 16) * 16; }
    private static long chunkMax(int block) { return chunkMin(block) + 15; }

    /** Each cell's palette index, in cell order. Only for biomes that passed {@link #problems}. */
    public int[] indices() {
        var out = new int[(int) cells()];
        int at = 0;
        for (int i = 0; i < runs.length; i += 2) {
            java.util.Arrays.fill(out, at, at + runs[i], runs[i + 1]);
            at += runs[i];
        }
        return out;
    }

    /** Where cell {@code (x, y, z)} (absolute cell coordinates inside the box) sits in {@link #indices}. */
    public int index(int x, int y, int z) { return ((y - originY) * sizeZ + (z - originZ)) * sizeX + (x - originX); }

    public boolean contains(int x, int y, int z) {
        return x >= originX && x < originX + sizeX && y >= originY && y < originY + sizeY && z >= originZ && z < originZ + sizeZ;
    }

    /** Packs {@code ids}, one biome id per cell in cell order, into runs. */
    public static PackBiomes of(int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ, String[] ids) {
        if ((long) sizeX * sizeY * sizeZ != ids.length) throw new IllegalArgumentException("cell count and box differ");
        Map<String, Integer> palette = new LinkedHashMap<>();
        var runs = new ArrayList<Integer>();
        String last = null;
        int length = 0;
        for (var id : ids) {
            if (id.equals(last)) { length++; continue; }
            if (last != null) { runs.add(length); runs.add(palette.get(last)); }
            palette.putIfAbsent(id, palette.size());
            last = id;
            length = 1;
        }
        if (last != null) { runs.add(length); runs.add(palette.get(last)); }
        return new PackBiomes(originX, originY, originZ, sizeX, sizeY, sizeZ, List.copyOf(palette.keySet()),
                runs.stream().mapToInt(Integer::intValue).toArray());
    }

    // Records compare arrays by identity; packs are compared by content (round-trip tests, equal bytes).
    @Override public boolean equals(Object other) {
        return other instanceof PackBiomes b && originX == b.originX && originY == b.originY && originZ == b.originZ
                && sizeX == b.sizeX && sizeY == b.sizeY && sizeZ == b.sizeZ && palette.equals(b.palette) && java.util.Arrays.equals(runs, b.runs);
    }
    @Override public int hashCode() {
        return java.util.Objects.hash(originX, originY, originZ, sizeX, sizeY, sizeZ, palette, java.util.Arrays.hashCode(runs));
    }
}
