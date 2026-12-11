package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.PackMaps;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/**
 * A pack's map pictures (issue 151) between a world and the pack's {@code maps.nbt}. Only a {@code filled_map} in an
 * item frame counts: that is where a client draws the picture; in an armor stand's hand or an item display it is the
 * item's icon, and containers are emptied on install anyway.
 * <p>Both directions work on tile NBT, not on the world. {@link #capture} swaps each framed map's id for the index of
 * its sheet, so a pack never holds a server's ids; {@link #place} swaps the indices for ids taken fresh from the
 * server ({@code ServerLevel.getFreeMapId}), before the tiles are placed. Ids must be the server's own and never
 * reused: a client keeps the maps it was sent by id across dimension changes (see {@code LobbyLevel}).
 */
// TODO: [Refactor] Leans on 26.3's entity NBT: an item frame's stack under "Item", the id under the stack's
// components as "minecraft:map_id" (MapId.CODEC, an int). After a Minecraft upgrade check both, and that
// MapItemSavedData.locked() still copies the colours.
public final class PackMapIO {
    /** The pack entry, gzip NBT like a tile. */
    public static final String ENTRY = "maps.nbt";
    static final String MAP_ID = "minecraft:map_id", FILLED_MAP = "minecraft:filled_map";
    static final Set<String> FRAMES = Set.of("minecraft:item_frame", "minecraft:glow_item_frame");

    private PackMapIO() {}

    /**
     * The pictures of the maps framed in freshly captured {@code tiles}, as {@code level} holds them now; null when
     * there are none, which a pack then leaves out. Edits the tiles: a framed map's id becomes its sheet's index, and a
     * map {@code level} has no data for (it shows blank there too) loses its id.
     */
    public static PackMaps capture(ServerLevel level, Collection<CompoundTag> tiles) throws PackException {
        var indices = new HashMap<Integer, Integer>();
        var sheets = new ArrayList<PackMaps.Sheet>();
        framedMaps(tiles, (components, id) -> {
            int index = indices.computeIfAbsent(id, key -> {
                // Past the limit nothing more is copied; the build fails below.
                var data = sheets.size() > PackMaps.MAX_SHEETS ? null : level.getMapData(new MapId(key));
                if (data == null) return -1;
                sheets.add(new PackMaps.Sheet(data.scale, data.centerX, data.centerZ, data.colors));
                return sheets.size() - 1;
            });
            if (index < 0) components.remove(MAP_ID);
            else components.putInt(MAP_ID, index);
        });
        if (sheets.size() > PackMaps.MAX_SHEETS)
            throw new PackException("展示框里的地图太多：超过 " + PackMaps.MAX_SHEETS + " 张不同的地图");
        return sheets.isEmpty() ? null : new PackMaps(sheets);
    }

    /**
     * Gives every sheet that a frame in {@code tiles} shows a map of its own in {@code level}, under a new server id,
     * and edits the tiles to carry those ids. Once per read pack, on the server thread, before the tiles are placed;
     * the tiles must be sanitized, which leaves only indices into {@code maps} ({@link TileSanitizer}). Returns how
     * many maps were made. The data lives where {@code level} keeps its maps, so a lobby dimension's go when it is
     * deleted.
     */
    public static int place(ServerLevel level, PackMaps maps, Collection<CompoundTag> tiles) {
        var ids = new HashMap<Integer, Integer>();
        framedMaps(tiles, (components, index) -> {
            // The sanitizer has dropped these already; an index must never be read as a map id.
            if (maps == null || index < 0 || index >= maps.sheets().size()) { components.remove(MAP_ID); return; }
            components.putInt(MAP_ID, ids.computeIfAbsent(index, key -> {
                var id = level.getFreeMapId();
                level.setMapData(id, picture(level, maps.sheets().get(key)));
                return id.id();
            }));
        });
        return ids.size();
    }

    /**
     * A locked map that tracks no one: its picture never changes, and hanging it draws no frame marker or player on
     * it. It claims {@code level}'s dimension, the only one it can be looked at in.
     */
    private static MapItemSavedData picture(ServerLevel level, PackMaps.Sheet sheet) {
        // createFresh snaps the centre to the grid vanilla maps of that scale lie on, where a captured one already is.
        var blank = MapItemSavedData.createFresh(sheet.centerX(), sheet.centerZ(), (byte) sheet.scale(), false, false, level.dimension());
        blank.colors = sheet.colors();
        return blank.locked();
    }

    /** Calls {@code each} with the item components and map id of every {@code filled_map} in an item frame. */
    private static void framedMaps(Collection<CompoundTag> tiles, ObjIntConsumer<CompoundTag> each) {
        for (var tile : tiles) {
            for (var entry : tile.getListOrEmpty("entities")) {
                var nbt = entry instanceof CompoundTag e ? e.getCompound("nbt").orElse(null) : null;
                if (nbt == null || !FRAMES.contains(TileSanitizer.namespaced(nbt.getStringOr("id", "")))) continue;
                var stack = nbt.getCompound("Item").orElse(null);
                if (stack == null || !FILLED_MAP.equals(TileSanitizer.namespaced(stack.getStringOr("id", "")))) continue;
                var components = stack.getCompound("components").orElse(null);
                if (components == null) continue;
                components.getInt(MAP_ID).ifPresent(id -> each.accept(components, id));
            }
        }
    }

    static CompoundTag toNbt(PackMaps maps) {
        var list = new ListTag();
        for (var sheet : maps.sheets()) {
            var tag = new CompoundTag();
            tag.putInt("scale", sheet.scale());
            tag.putIntArray("center", new int[]{sheet.centerX(), sheet.centerZ()});
            tag.putByteArray("colors", sheet.colors());
            list.add(tag);
        }
        var tag = new CompoundTag();
        tag.put("maps", list);
        return tag;
    }

    /** The entry as written, checked ({@link PackMaps#problems}). */
    static PackMaps fromNbt(CompoundTag tag) throws PackException {
        var list = tag.getList("maps").orElse(null);
        // Counted before anything is copied out of the tags.
        if (list == null || list.isEmpty() || list.size() > PackMaps.MAX_SHEETS) throw new PackException(ENTRY + " 格式错误");
        var sheets = new ArrayList<PackMaps.Sheet>();
        for (var element : list) {
            var sheet = element instanceof CompoundTag c ? c : null;
            var scale = sheet == null ? null : sheet.getInt("scale").orElse(null);
            var center = sheet == null ? null : sheet.getIntArray("center").orElse(null);
            var colors = sheet == null ? null : sheet.getByteArray("colors").orElse(null);
            if (scale == null || center == null || center.length != 2 || colors == null || colors.length != PackMaps.PIXELS)
                throw new PackException(ENTRY + " 格式错误");
            sheets.add(new PackMaps.Sheet(scale, center[0], center[1], colors));
        }
        var maps = new PackMaps(sheets);
        var problems = maps.problems();
        if (!problems.isEmpty()) throw new PackException(ENTRY + "：" + String.join("；", problems));
        return maps;
    }
}
