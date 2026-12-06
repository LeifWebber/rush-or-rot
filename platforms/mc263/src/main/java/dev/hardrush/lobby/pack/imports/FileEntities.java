package dev.hardrush.lobby.pack.imports;

import dev.hardrush.core.lobby.plan.MarkerTags;
import dev.hardrush.lobby.pack.TileSanitizer;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Entities a building file carries (issue 166), on their way into {@link TileAssembler}. Nothing here decides what may
 * enter a world: every entity still goes through {@code TileSanitizer} with the rest of the tile. This only puts each
 * one in the building's frame, keeps a hostile file from making the conversion copy without end ({@link #MAX_NODES},
 * {@link #MAX_DEPTH}) and, once the tiles are upgraded ({@link #settle}), takes off the HardRush bindings they brought
 * along, so bindings come from the manifest or the builders alone.
 * <p>
 * Every format stores an entity's place (its position in the building) apart from the data the game saved, whose own
 * positions ({@code Pos}, a painting's {@code block_pos}, a {@code leash} tied to a fence) are in whatever frame the
 * exporting tool left them: the world for vanilla templates and WorldEdit, the region's corner for Litematica. All three
 * tools shift a whole entity by whole blocks, so the difference between its place and its own {@code Pos}, rounded,
 * moves the cells in its data to the building's frame. Data without a {@code Pos} gives no such difference: a
 * painting then hangs at the cell it stands in, as any other entity, and a leash goes.
 */
public final class FileEntities {
    /**
     * Entities one file may bring into the conversion, riders counted: the rest are not copied. Four times what a pack
     * may hold ({@link TileSanitizer#MAX_ENTITIES}), since the sanitizer still drops whatever a pack does not take (mobs
     * a schematic picked up); a file with more than that is not a lobby, and copying, re-cutting and upgrading every one
     * of them first would only cost the server.
     */
    static final int MAX_NODES = 4 * TileSanitizer.MAX_ENTITIES;
    /** How many riders may stack on one entity: as the sanitizer keeps them ({@link TileSanitizer#MAX_RIDER_DEPTH}). */
    static final int MAX_DEPTH = TileSanitizer.MAX_RIDER_DEPTH;
    /** Kinds the completion notice names before summing up the rest. */
    static final int SHOWN_KINDS = 8;
    /** Characters of one id the completion notice shows; ids come from the file. */
    static final int SHOWN_ID_LENGTH = 64;

    private static final String PAINTING = "minecraft:painting";

    private final TileAssembler assembler;
    private final int sx, sy, sz;
    /** Entity trees copied so far, riders counted; across every region of a Litematica file. */
    private int nodes;
    private int dropped, overflow, tooDeep;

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

    void add(double x, double y, double z, CompoundTag nbt) { add(x, y, z, nbt, null); }

    /**
     * Adds the entity whose data is {@code nbt} (with its {@code id}), standing at {@code (x, y, z)} in the building's
     * frame, or counts it as dropped when it has no id or its cell lies outside the building. {@code nbt} is copied, as
     * far as {@link #MAX_NODES} and {@link #MAX_DEPTH} let it. {@code hangsAt}: the cell the file itself names for an
     * entity hanging on a block (a vanilla template's {@code blockPos}), in the building's frame; null when it names none.
     */
    void add(double x, double y, double z, CompoundTag nbt, int[] hangsAt) {
        var id = nbt.getStringOr("id", "");
        if (id.isEmpty() || !inside(x, y, z)) { dropped++; return; }
        if (nodes >= MAX_NODES) { overflow += count(nbt); return; }
        var data = copy(nbt, 0);
        var shift = shift(x, y, z, data);
        long[] cell = {floor(x), floor(y), floor(z)};
        // As StructureTemplate.fillEntityList: a painting's template cell is the block it hangs from, any other's the
        // cell it stands in. A vanilla template says which; an even-sized painting's centre is a block off it.
        if (hangsAt != null && hangs(data) && inside(hangsAt[0], hangsAt[1], hangsAt[2])) {
            cell = new long[] {hangsAt[0], hangsAt[1], hangsAt[2]};
        } else if (shift != null && PAINTING.equals(StructureImports.namespaced(id)) && data.get("block_pos") instanceof IntArrayTag at && at.size() == 3) {
            var anchor = at.getAsIntArray();
            cell = new long[] {(long) anchor[0] + shift[0], (long) anchor[1] + shift[1], (long) anchor[2] + shift[2]};
            if (!inside(cell[0], cell[1], cell[2])) { dropped++; return; }
        }
        if (shift != null) {
            TileAssembler.shiftLeash(data, shift[0], shift[1], shift[2]);
            leashesInside(data);
        } else dropLeash(data);
        assembler.addEntity(x, y, z, new int[] {(int) cell[0], (int) cell[1], (int) cell[2]}, data);
    }

    /** Counts an entity the reader could not even place (no position, not a compound). */
    void drop() { dropped++; }

    /**
     * The notes for {@link ImportedStructure#notes} on the entities left out: outside the building or without the id
     * and position a game needs to spawn them, past {@link #MAX_NODES}, riders stacked past {@link #MAX_DEPTH}. None
     * when there were none.
     */
    void note(List<String> notes) {
        if (dropped > 0) notes.add("建筑范围外或数据不全的 " + dropped + " 个实体已丢弃");
        if (overflow > 0) notes.add("实体超出数量上限（" + MAX_NODES + " 个），已丢弃 " + overflow + " 个");
        if (tooDeep > 0) notes.add("叠得超过 " + MAX_DEPTH + " 层的乘客已丢弃 " + tooDeep + " 个");
    }

    /**
     * A copy of {@code nbt}, its riders ({@code Passengers}, and {@code Riding} as data from before 1.9 nests them) only
     * while {@link #MAX_NODES} lasts and no deeper than {@link #MAX_DEPTH}; what is left out is counted.
     */
    private CompoundTag copy(CompoundTag nbt, int depth) {
        nodes++;
        var out = new CompoundTag();
        for (var key : nbt.keySet()) {
            if (key.equals("Passengers") || key.equals("Riding")) continue;
            var value = nbt.get(key);
            if (value != null) out.put(key, value.copy());
        }
        if (nbt.get("Passengers") instanceof ListTag riders) {
            var kept = new ListTag();
            for (var rider : riders) {
                var copied = rider(rider, depth);
                if (copied != null) kept.add(copied);
            }
            if (!kept.isEmpty()) out.put("Passengers", kept);
        }
        var mount = nbt.get("Riding");
        if (mount != null) {
            var copied = rider(mount, depth);
            if (copied != null) out.put("Riding", copied);
        }
        return out;
    }

    private CompoundTag rider(Tag tag, int depth) {
        if (!(tag instanceof CompoundTag rider)) { dropped++; return null; }
        if (depth >= MAX_DEPTH) { tooDeep += count(rider); return null; }
        if (nodes >= MAX_NODES) { overflow += count(rider); return null; }
        return copy(rider, depth + 1);
    }

    /** The entity and everything riding it, however deep; the file's own nesting depth is capped by its reader. */
    private static int count(CompoundTag nbt) {
        int n = 1;
        for (var rider : nbt.getListOrEmpty("Passengers")) n += rider instanceof CompoundTag r ? count(r) : 1;
        if (nbt.get("Riding") instanceof CompoundTag mount) n += count(mount);
        return n;
    }

    /** Data of an entity hanging on a block: {@code block_pos} now, {@code TileX/Y/Z} before 1.20.5's fix renamed it. */
    private static boolean hangs(CompoundTag data) {
        return data.contains("block_pos") || data.contains("TileX");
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

    /** A leash shifted outside the building cannot be tied to a fence of it: it goes, on the entity and every rider. */
    private void leashesInside(CompoundTag nbt) {
        if (nbt.get("leash") instanceof IntArrayTag leash && leash.size() == 3) {
            var at = leash.getAsIntArray();
            if (!inside(at[0], at[1], at[2])) nbt.remove("leash");
        }
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) leashesInside(r);
        if (nbt.get("Riding") instanceof CompoundTag mount) leashesInside(mount);
    }

    private static void dropLeash(CompoundTag nbt) {
        if (nbt.get("leash") instanceof IntArrayTag) nbt.remove("leash");
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) dropLeash(r);
        if (nbt.get("Riding") instanceof CompoundTag mount) dropLeash(mount);
    }

    private static long floor(double v) {
        return Double.isFinite(v) && Math.abs(v) < Integer.MAX_VALUE ? (long) Math.floor(v) : Long.MIN_VALUE;
    }

    // ---- after the DataFixer: the entities as the game reads them ----

    /**
     * Readies an upgraded tile's entities for the sanitizer: each id, its riders' too, namespaced, and every
     * {@code hardrush.*} scoreboard tag taken off, other tags staying. After the DataFixer, not before: it maps old ids
     * by their exact spelling ({@code EntityIdFix}: {@code ArmorStand}, not {@code minecraft:ArmorStand}), and turns old
     * {@code Riding} into riders ({@code EntityRidingToPassengersFix}), whose tags count as much as their vehicle's.
     */
    static void settle(CompoundTag tile) {
        for (var entry : tile.getListOrEmpty("entities"))
            if (entry instanceof CompoundTag e) e.getCompound("nbt").ifPresent(FileEntities::settleEntity);
    }

    private static void settleEntity(CompoundTag nbt) {
        var id = nbt.getStringOr("id", "");
        if (!id.isEmpty()) nbt.putString("id", StructureImports.namespaced(id));
        // The DataFixer leaves a copy of the old vehicle under the rider; the game has not read it since 1.9.
        nbt.remove("Riding");
        stripBindings(nbt);
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) settleEntity(r);
    }

    /** Takes every {@code hardrush.*} scoreboard tag off this one entity; other tags stay. */
    private static void stripBindings(CompoundTag nbt) {
        if (!(nbt.get("Tags") instanceof ListTag tags)) return;
        var kept = new ListTag();
        for (var tag : tags) {
            if (tag instanceof StringTag(String value) && value.startsWith(MarkerTags.PREFIX)) continue;
            kept.add(tag);
        }
        if (kept.isEmpty()) nbt.remove("Tags");
        else nbt.put("Tags", kept);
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
     * and how many of each, from the census before and after it ran. Nothing when the building had none. The ids come
     * from the file: at most {@link #SHOWN_KINDS} kinds are named, most dropped first, each shown printable and cut to
     * {@link #SHOWN_ID_LENGTH} characters; the rest are summed up.
     */
    public static List<String> remarks(Map<String, Integer> before, Map<String, Integer> after) {
        long total = before.values().stream().mapToLong(Integer::longValue).sum();
        if (total == 0) return List.of();
        long kept = after.values().stream().mapToLong(Integer::longValue).sum();
        var lines = new ArrayList<String>();
        lines.add("保留了 " + kept + " 个实体");
        var removed = new ArrayList<Map.Entry<String, Integer>>();
        before.forEach((id, n) -> {
            int gone = n - after.getOrDefault(id, 0);
            if (gone > 0) removed.add(Map.entry(id, gone));
        });
        if (removed.isEmpty()) return List.copyOf(lines);
        removed.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
        var shown = new ArrayList<String>();
        for (var e : removed.subList(0, Math.min(SHOWN_KINDS, removed.size()))) shown.add(shownId(e.getKey()) + " ×" + e.getValue());
        var line = "大厅包不收的实体已丢弃：" + String.join("、", shown);
        if (removed.size() > SHOWN_KINDS) {
            var rest = removed.subList(SHOWN_KINDS, removed.size());
            line += "，另有 " + rest.size() + " 种共 " + rest.stream().mapToLong(Map.Entry::getValue).sum() + " 个";
        }
        lines.add(line);
        return List.copyOf(lines);
    }

    /** {@code id} with only printable characters, cut to {@link #SHOWN_ID_LENGTH} of them. */
    static String shownId(String id) {
        var out = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < id.length(); ) {
            int cp = id.codePointAt(i);
            i += Character.charCount(cp);
            if (!printable(cp)) continue;
            if (shown == SHOWN_ID_LENGTH) return out.append('…').toString();
            out.appendCodePoint(cp);
            shown++;
        }
        return out.isEmpty() ? "?" : out.toString();
    }

    private static boolean printable(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
            default -> true;
        };
    }
}
