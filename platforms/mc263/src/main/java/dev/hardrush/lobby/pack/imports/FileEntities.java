package dev.hardrush.lobby.pack.imports;

import dev.hardrush.core.lobby.plan.MarkerTags;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/**
 * Entities a building file carries (issue 166), on their way into {@link TileAssembler}. Nothing here decides what may
 * enter a world: every entity still goes through {@code TileSanitizer} with the rest of the tile. This only puts each
 * one in the building's frame and takes off the HardRush bindings it brought along, so bindings come from the
 * manifest or the builders alone.
 * <p>
 * Every format stores an entity's place (its position in the building) apart from the data the game saved, whose own
 * positions ({@code Pos}, a painting's {@code block_pos}, a {@code leash} tied to a fence) are in whatever frame the
 * exporting tool left them: the world for vanilla templates and WorldEdit, the region's corner for Litematica. All three
 * tools shift a whole entity by whole blocks, so the difference between its place and its own {@code Pos}, rounded,
 * moves the cells in its data to the building's frame. Data without a {@code Pos} gives no such difference: a
 * painting then hangs at the cell it stands in, as any other entity, and a leash goes.
 */
public final class FileEntities {
    private static final String PAINTING = "minecraft:painting";

    private final TileAssembler assembler;
    private final int sx, sy, sz;
    private int dropped;

    FileEntities(TileAssembler assembler, int sx, int sy, int sz) {
        this.assembler = assembler;
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
    }

    /** Whether the building's {@code [0, size)} box holds the cell of {@code (x, y, z)}; NaN or infinite never does. */
    boolean inside(double x, double y, double z) {
        return inside(floor(x), floor(y), floor(z));
    }

    private boolean inside(long x, long y, long z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sx && y < sy && z < sz;
    }

    /**
     * Adds the entity whose data is {@code nbt} (with its {@code id}), standing at {@code (x, y, z)} in the building's
     * frame, or counts it as dropped when it has no id or its cell lies outside the building. {@code nbt} is copied.
     */
    void add(double x, double y, double z, CompoundTag nbt) {
        var id = nbt.getStringOr("id", "");
        if (id.isEmpty() || !inside(x, y, z)) { dropped++; return; }
        var data = nbt.copy();
        data.putString("id", StructureImports.namespaced(id));
        stripBindings(data);
        var shift = shift(x, y, z, data);
        long[] cell = {floor(x), floor(y), floor(z)};
        // As StructureTemplate.fillEntityList: a painting's template cell is the block it hangs from, any other's the
        // cell it stands in.
        if (shift != null && PAINTING.equals(data.getStringOr("id", "")) && data.get("block_pos") instanceof IntArrayTag at && at.size() == 3) {
            var anchor = at.getAsIntArray();
            cell = new long[] {(long) anchor[0] + shift[0], (long) anchor[1] + shift[1], (long) anchor[2] + shift[2]};
            if (!inside(cell[0], cell[1], cell[2])) { dropped++; return; }
        }
        if (shift != null) TileAssembler.shiftLeash(data, (int) shift[0], (int) shift[1], (int) shift[2]);
        else dropLeash(data);
        assembler.addEntity(x, y, z, new int[] {(int) cell[0], (int) cell[1], (int) cell[2]}, data);
    }

    /** Counts an entity the reader could not even place (no position, not a compound). */
    void drop() { dropped++; }

    /**
     * The note for {@link ImportedStructure#notes} on the entities left out: outside the building or without the id
     * and position a game needs to spawn them. None when there were none.
     */
    void note(List<String> notes) {
        if (dropped > 0) notes.add("建筑范围外或数据不全的 " + dropped + " 个实体已丢弃");
    }

    /** From the entity's own frame to the building's, in whole blocks; null when its data has no usable {@code Pos}. */
    private static long[] shift(double x, double y, double z, CompoundTag data) {
        var own = data.getListOrEmpty("Pos");
        if (own.size() != 3) return null;
        double[] d = {x - own.getDoubleOr(0, Double.NaN), y - own.getDoubleOr(1, Double.NaN), z - own.getDoubleOr(2, Double.NaN)};
        var out = new long[3];
        for (int i = 0; i < 3; i++) {
            // Beyond an int, the cells shifted by it could not be in the building anyway.
            if (!(Math.abs(d[i]) < Integer.MAX_VALUE)) return null;
            out[i] = Math.round(d[i]);
        }
        return out;
    }

    private static void dropLeash(CompoundTag nbt) {
        if (nbt.get("leash") instanceof IntArrayTag) nbt.remove("leash");
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) dropLeash(r);
    }

    /** Takes every {@code hardrush.*} scoreboard tag off the entity and its riders; other tags stay. */
    static void stripBindings(CompoundTag nbt) {
        if (nbt.get("Tags") instanceof ListTag tags) {
            var kept = new ListTag();
            for (var tag : tags) {
                if (tag instanceof StringTag(String value) && value.startsWith(MarkerTags.PREFIX)) continue;
                kept.add(tag);
            }
            if (kept.isEmpty()) nbt.remove("Tags");
            else nbt.put("Tags", kept);
        }
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) stripBindings(r);
    }

    private static long floor(double v) {
        return Double.isFinite(v) && Math.abs(v) < Integer.MAX_VALUE ? (long) Math.floor(v) : Long.MIN_VALUE;
    }

    // ---- after sanitizing: what the import kept and what it dropped ----

    /** How many entities of each (namespaced) id the tiles hold, riders included. */
    public static Map<String, Integer> census(Collection<CompoundTag> tiles) {
        var out = new TreeMap<String, Integer>();
        for (var tile : tiles)
            for (var entry : tile.getListOrEmpty("entities"))
                if (entry instanceof CompoundTag e) count(e.getCompoundOrEmpty("nbt"), out);
        return out;
    }

    private static void count(CompoundTag nbt, Map<String, Integer> out) {
        var id = nbt.getStringOr("id", "");
        out.merge(id.isEmpty() ? "?" : StructureImports.namespaced(id), 1, Integer::sum);
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) count(r, out);
    }

    /**
     * The completion notice's lines for a building's entities: how many stayed, then which kinds the sanitizer dropped
     * and how many of each, from the census before and after it ran. Nothing when the building had none.
     */
    public static List<String> remarks(Map<String, Integer> before, Map<String, Integer> after) {
        int total = before.values().stream().mapToInt(Integer::intValue).sum();
        if (total == 0) return List.of();
        int kept = after.values().stream().mapToInt(Integer::intValue).sum();
        var lines = new ArrayList<String>();
        lines.add("保留了 " + kept + " 个实体");
        var removed = new ArrayList<String>();
        new TreeMap<>(before).forEach((id, n) -> {
            int gone = n - after.getOrDefault(id, 0);
            if (gone > 0) removed.add(id + " ×" + gone);
        });
        if (!removed.isEmpty()) lines.add("大厅包不收的实体已丢弃：" + String.join("、", removed));
        return List.copyOf(lines);
    }
}
