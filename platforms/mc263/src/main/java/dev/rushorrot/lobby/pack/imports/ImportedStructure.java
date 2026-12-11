package dev.rushorrot.lobby.pack.imports;

import dev.rushorrot.lobby.pack.PackException;
import dev.rushorrot.lobby.pack.PackTiles;
import dev.rushorrot.lobby.pack.TileKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/**
 * A converted building file: structure-template tiles in coordinates relative to the building's minimum corner,
 * still at the file's data version and not yet sanitized. {@code notes} says what the conversion left out.
 */
public record ImportedStructure(int dataVersion, int sizeX, int sizeY, int sizeZ,
                                Map<TileKey, CompoundTag> tiles, List<String> notes) {
    public ImportedStructure {
        tiles = Map.copyOf(tiles);
        notes = List.copyOf(notes);
    }

    /**
     * {@link #placedAt}, each tile then upgraded to this game's data version ({@link PackTiles#upgrade}) and its entities
     * settled ({@link FileEntities#settle}): what the sanitizer gets, in {@link TileKey#ORDER}.
     */
    public List<Map.Entry<TileKey, CompoundTag>> upgradedAt(int originX, int originY, int originZ) {
        var out = new ArrayList<Map.Entry<TileKey, CompoundTag>>();
        for (var entry : placedAt(originX, originY, originZ).entrySet()) {
            var tile = PackTiles.upgrade(entry.getValue(), dataVersion);
            FileEntities.settle(tile);
            out.add(Map.entry(entry.getKey(), tile));
        }
        return out;
    }

    /**
     * Moves the whole structure, blocks and entities, so its minimum corner sits at the world position, and re-cuts it
     * into world-aligned tiles; an entity goes with the tile holding its {@code blockPos}.
     */
    public Map<TileKey, CompoundTag> placedAt(int originX, int originY, int originZ) {
        var assembler = new TileAssembler(dataVersion, Long.MAX_VALUE);
        try {
            for (var entry : tiles.entrySet()) {
                var key = entry.getKey();
                var palette = entry.getValue().getListOrEmpty("palette");
                var states = new StateEntry[palette.size()];
                for (int i = 0; i < states.length; i++) states[i] = StateEntry.fromTag(palette.getCompoundOrEmpty(i));
                for (var tag : entry.getValue().getListOrEmpty("blocks")) {
                    if (!(tag instanceof CompoundTag block)) continue;
                    ListTag pos = block.getListOrEmpty("pos");
                    int x = originX + key.originX() + pos.getIntOr(0, 0);
                    int y = originY + key.originY() + pos.getIntOr(1, 0);
                    int z = originZ + key.originZ() + pos.getIntOr(2, 0);
                    assembler.put(x, y, z, states[block.getIntOr("state", 0)]);
                    block.getCompound("nbt").ifPresent(nbt -> assembler.setBlockEntity(x, y, z, nbt.copy()));
                }
                int dx = originX + key.originX(), dy = originY + key.originY(), dz = originZ + key.originZ();
                for (var tag : entry.getValue().getListOrEmpty("entities")) {
                    if (!(tag instanceof CompoundTag entity)) continue;
                    var nbt = entity.getCompoundOrEmpty("nbt").copy();
                    ListTag pos = entity.getListOrEmpty("pos"), cell = entity.getListOrEmpty("blockPos");
                    TileAssembler.shiftLeash(nbt, dx, dy, dz);
                    assembler.addEntity(dx + pos.getDoubleOr(0, 0), dy + pos.getDoubleOr(1, 0), dz + pos.getDoubleOr(2, 0),
                            new int[] {dx + cell.getIntOr(0, 0), dy + cell.getIntOr(1, 0), dz + cell.getIntOr(2, 0)}, nbt);
                }
            }
        } catch (PackException unreachable) {
            throw new IllegalStateException("unbounded assembler refused a block", unreachable);
        }
        return assembler.build();
    }
}
