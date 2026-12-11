package dev.rushorrot.lobby.pack.imports;

import dev.rushorrot.lobby.pack.PackException;
import dev.rushorrot.lobby.pack.TileKey;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;

/**
 * Collects blocks and entities by position and writes them out as 48³ structure-template tiles. Memory is one int array
 * per touched tile, not one tag per block, until {@link #build}.
 * <p>
 * Entities come out as {@code PackCapture} writes them: each in the one tile holding its {@code blockPos}, with
 * {@code pos} and {@code blockPos} relative to that tile's origin, a leash tied to a block relative to it too, and no
 * {@code UUID}. The positions inside the entity's own data ({@code Pos}, its riders' {@code Pos}, {@code block_pos})
 * are written as the same tile-relative ones; {@code PackPlacer} sets them from the entry anyway.
 */
final class TileAssembler {
    private static final int N = TileKey.SIZE, CELLS = N * N * N;

    private static final class Tile {
        final int[] cells = new int[CELLS];
        final List<StateEntry> palette = new ArrayList<>();
        final Map<String, Integer> paletteIndex = new HashMap<>();
        final Map<Integer, CompoundTag> blockEntities = new HashMap<>();
        final ListTag entities = new ListTag();
    }

    private final int dataVersion;
    private final long maxBlocks;
    private final Map<TileKey, Tile> tiles = new HashMap<>();
    private long blocks;
    private TileKey lastKey;
    private Tile lastTile;

    TileAssembler(int dataVersion, long maxBlocks) {
        this.dataVersion = dataVersion;
        this.maxBlocks = maxBlocks;
    }

    private Tile tile(int x, int y, int z, boolean create) {
        var key = TileKey.of(x, y, z);
        if (key.equals(lastKey)) return lastTile;
        var tile = create ? tiles.computeIfAbsent(key, k -> new Tile()) : tiles.get(key);
        if (tile != null) { lastKey = key; lastTile = tile; }
        return tile;
    }

    private static int cell(int x, int y, int z) {
        return Math.floorMod(x, N) + Math.floorMod(z, N) * N + Math.floorMod(y, N) * N * N;
    }

    /** Places a block (not air; callers filter) and drops any block entity already there. Returns true when it replaced a block. */
    boolean put(int x, int y, int z, StateEntry state) throws PackException {
        var tile = tile(x, y, z, true);
        int index = cell(x, y, z);
        int local = tile.paletteIndex.computeIfAbsent(state.key, k -> { tile.palette.add(state); return tile.palette.size(); });
        boolean replaced = tile.cells[index] != 0;
        tile.cells[index] = local;
        tile.blockEntities.remove(index);
        if (!replaced && ++blocks > maxBlocks)
            throw new PackException("建筑太大：非空气方块超过 " + maxBlocks + " 个");
        return replaced;
    }

    /** Attaches a block entity to an already placed block; false (and dropped) when that position holds nothing. */
    boolean setBlockEntity(int x, int y, int z, CompoundTag nbt) {
        var tile = tile(x, y, z, false);
        int index = cell(x, y, z);
        if (tile == null || tile.cells[index] == 0) return false;
        tile.blockEntities.put(index, nbt);
        return true;
    }

    /**
     * Adds an entity standing at {@code (x, y, z)} whose template {@code blockPos} (its cell, or a painting's anchor) is
     * {@code cell}, both in this assembler's frame. {@code nbt} is taken over; a leash tied to a block in it must
     * already be in this frame too.
     */
    void addEntity(double x, double y, double z, int[] cell, CompoundTag nbt) {
        var key = TileKey.of(cell[0], cell[1], cell[2]);
        var tile = tile(cell[0], cell[1], cell[2], true);
        double px = x - key.originX(), py = y - key.originY(), pz = z - key.originZ();
        int[] local = {cell[0] - key.originX(), cell[1] - key.originY(), cell[2] - key.originZ()};
        if (nbt.contains("block_pos")) nbt.putIntArray("block_pos", local.clone());
        shiftLeash(nbt, -key.originX(), -key.originY(), -key.originZ());
        detach(nbt, px, py, pz);
        var entry = new CompoundTag();
        entry.put("pos", doubles(px, py, pz));
        entry.put("blockPos", ints(local));
        entry.put("nbt", nbt);
        tile.entities.add(entry);
    }

    /** Puts {@code nbt} and its riders at one spot and drops their {@code UUID}s, as {@code PackPlacer} places them. */
    private static void detach(CompoundTag nbt, double x, double y, double z) {
        nbt.put("Pos", doubles(x, y, z));
        nbt.remove("UUID");
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) detach(r, x, y, z);
    }

    /**
     * Moves a leash tied to a block ({@code Leashable}'s {@code leash} as a cell, an int array) by the given amount, on
     * the entity and every rider (old data's {@code Riding} included, which the DataFixer turns into a vehicle). A leash
     * held by an entity ({@code {UUID}}) is left alone; the sanitizer drops it. One that would leave the int range goes:
     * wrapped around, it could land on any cell, a fence of the building among them.
     */
    static void shiftLeash(CompoundTag nbt, long dx, long dy, long dz) {
        if (nbt.get("leash") instanceof IntArrayTag leash && leash.size() == 3) {
            var at = leash.getAsIntArray();
            long x = at[0] + dx, y = at[1] + dy, z = at[2] + dz;
            if (fits(x) && fits(y) && fits(z)) nbt.putIntArray("leash", new int[] {(int) x, (int) y, (int) z});
            else nbt.remove("leash");
        }
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) shiftLeash(r, dx, dy, dz);
        if (nbt.get("Riding") instanceof CompoundTag mount) shiftLeash(mount, dx, dy, dz);
    }

    private static boolean fits(long v) { return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE; }

    Map<TileKey, CompoundTag> build() {
        var sorted = new TreeMap<TileKey, Tile>(TileKey.ORDER);
        sorted.putAll(tiles);
        var out = new LinkedHashMap<TileKey, CompoundTag>();
        sorted.forEach((key, tile) -> out.put(key, write(tile)));
        return out;
    }

    private CompoundTag write(Tile tile) {
        var tag = new CompoundTag();
        tag.put("size", ints(N, N, N));
        var palette = new ListTag();
        for (var state : tile.palette) palette.add(state.tag.copy());
        tag.put("palette", palette);
        var blockList = new ListTag();
        for (int i = 0; i < CELLS; i++) {
            if (tile.cells[i] == 0) continue;
            var block = new CompoundTag();
            block.put("pos", ints(i % N, i / (N * N), i / N % N));
            block.putInt("state", tile.cells[i] - 1);
            var nbt = tile.blockEntities.get(i);
            if (nbt != null) block.put("nbt", nbt);
            blockList.add(block);
        }
        tag.put("blocks", blockList);
        tag.put("entities", tile.entities.copy());
        tag.putInt("DataVersion", dataVersion);
        return tag;
    }

    private static ListTag doubles(double... values) {
        var list = new ListTag();
        for (double v : values) list.add(DoubleTag.valueOf(v));
        return list;
    }

    private static ListTag ints(int... values) {
        var list = new ListTag();
        for (int v : values) list.add(IntTag.valueOf(v));
        return list;
    }
}
