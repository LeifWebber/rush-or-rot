package dev.rushorrot.lobby.pack.imports;

import dev.rushorrot.lobby.pack.PackException;
import java.util.ArrayList;
import net.minecraft.nbt.CompoundTag;

/** Sponge Schematic, versions 2 and 3. */
final class SchemReader {
    private static final int MAX_PALETTE_INDEX = 1 << 20;

    private SchemReader() {}

    static ImportedStructure read(CompoundTag file, ImportLimits limits) throws PackException {
        // v3 nests everything under "Schematic"; v2 keeps it at the root.
        var root = file.getCompound("Schematic").orElse(file);
        int version = root.getIntOr("Version", 0);
        if (version == 1) throw new PackException(".schem 版本 1 已过时，请用 WorldEdit 载入后另存为新版 .schem");
        if (version != 2 && version != 3) throw new PackException("不支持的 .schem 版本：" + version);
        boolean v3 = version == 3;

        int dataVersion = root.getIntOr("DataVersion", 0);
        StructureImports.checkDataVersion(dataVersion, limits);
        int w = root.getShortOr("Width", (short) 0) & 0xFFFF;
        int h = root.getShortOr("Height", (short) 0) & 0xFFFF;
        int l = root.getShortOr("Length", (short) 0) & 0xFFFF;
        StructureImports.checkSize(limits, w, h, l);

        var blocks = v3 ? root.getCompoundOrEmpty("Blocks") : root;
        var palette = palette(blocks.getCompoundOrEmpty("Palette"));
        var data = blocks.getByteArray(v3 ? "Data" : "BlockData").orElseThrow(() -> new PackException(".schem 缺少方块数据"));

        long volume = (long) w * h * l;
        var assembler = new TileAssembler(dataVersion, ImportLimits.MAX_BLOCKS);
        int at = 0;
        long index = 0;
        while (at < data.length) {
            if (index >= volume) throw new PackException(".schem 的方块数据比尺寸多");
            int value = 0, shift = 0, b;
            do {
                if (at >= data.length) throw new PackException(".schem 的方块数据在变长整数中间被截断");
                if (shift > 28) throw new PackException(".schem 的方块数据里有过长的变长整数");
                b = data[at++];
                value |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0);
            if (value < 0 || value >= palette.length || palette[value] == null)
                throw new PackException(".schem 的方块引用了不存在的调色板编号：" + value);
            var state = palette[value];
            if (!state.skipped()) {
                int x = (int) (index % w), z = (int) (index / w % l), y = (int) (index / ((long) w * l));
                assembler.put(x, y, z, state);
            }
            index++;
        }
        if (index != volume) throw new PackException(".schem 的方块数据比尺寸少：" + index + " / " + volume);

        for (var tag : blocks.getListOrEmpty("BlockEntities")) {
            if (!(tag instanceof CompoundTag entity)) throw new PackException(".schem 的方块实体格式不对");
            var pos = entity.getIntArray("Pos").orElse(null);
            if (pos == null || pos.length != 3) throw new PackException(".schem 的方块实体缺少坐标");
            if (pos[0] < 0 || pos[1] < 0 || pos[2] < 0 || pos[0] >= w || pos[1] >= h || pos[2] >= l)
                throw new PackException(".schem 的方块实体坐标超出尺寸：" + pos[0] + "," + pos[1] + "," + pos[2]);
            var id = entity.getStringOr("Id", "");
            if (id.isEmpty()) continue;
            // v2 flattens the entity's data next to Pos/Id; v3 nests it under Data.
            var nbt = (v3 ? entity.getCompoundOrEmpty("Data") : entity).copy();
            nbt.remove("Pos");
            nbt.remove("Id");
            nbt.remove("x");
            nbt.remove("y");
            nbt.remove("z");
            nbt.putString("id", StructureImports.namespaced(id));
            assembler.setBlockEntity(pos[0], pos[1], pos[2], nbt);
        }

        var entities = new FileEntities(assembler, w, h, l);
        var offset = !v3 && worldEdit(root) ? root.getIntArray("Offset").filter(o -> o.length == 3).orElse(new int[3]) : new int[3];
        for (var tag : root.getListOrEmpty("Entities")) {
            if (!(tag instanceof CompoundTag entity)) { entities.drop(); continue; }
            readEntity(entity, v3, offset, entities);
        }

        var notes = new ArrayList<String>();
        entities.note(notes);
        return new ImportedStructure(dataVersion, w, h, l, assembler.build(), notes);
    }

    /**
     * Whether a v2 file was written by WorldEdit, which alone stores {@code WEOffsetX/Y/Z} in its {@code Metadata}
     * ({@code SpongeSchematicV2Writer}). Its entity positions differ from the specification's, so the whole file is
     * read one way or the other, never entity by entity.
     */
    private static boolean worldEdit(CompoundTag root) {
        var metadata = root.getCompoundOrEmpty("Metadata");
        return metadata.getInt("WEOffsetX").isPresent() && metadata.getInt("WEOffsetY").isPresent() && metadata.getInt("WEOffsetZ").isPresent();
    }

    /**
     * An entity object: {@code Id} and {@code Pos} (doubles), its data flattened beside them (v2) or under {@code Data}
     * (v3). Both specifications put {@code Pos} relative to the schematic's {@code [0, 0, 0]}, without the offset;
     * WorldEdit keeps that for v3 but writes v2's as the world position it copied from ({@code WriterUtil.encodeEntity}
     * with {@code positionIsRelative} false), whose minimum corner it stores as {@code Offset}. {@code offset}: what to
     * subtract, that corner for a WorldEdit v2 file ({@link #worldEdit}), zero for any other.
     */
    private static void readEntity(CompoundTag entity, boolean v3, int[] offset, FileEntities entities) {
        var pos = entity.getListOrEmpty("Pos");
        var id = entity.getStringOr("Id", "");
        if (pos.size() != 3 || id.isEmpty()) { entities.drop(); return; }
        // Doubles minus ints: no wrap-around, and NaN or infinity stays outside the building.
        double x = pos.getDoubleOr(0, Double.NaN) - offset[0], y = pos.getDoubleOr(1, Double.NaN) - offset[1], z = pos.getDoubleOr(2, Double.NaN) - offset[2];
        // A view sharing the file's tags, not a copy: FileEntities copies what it keeps, within its limits.
        var source = v3 ? entity.getCompoundOrEmpty("Data") : entity;
        var nbt = new CompoundTag();
        for (var key : source.keySet()) if (v3 || !key.equals("Id")) nbt.put(key, source.get(key));
        nbt.putString("id", id);
        entities.add(x, y, z, nbt);
    }

    private static StateEntry[] palette(CompoundTag tag) throws PackException {
        int max = -1;
        for (var key : tag.keySet()) {
            int id = tag.getIntOr(key, -1);
            if (id < 0 || id > MAX_PALETTE_INDEX) throw new PackException(".schem 的调色板编号不合法：" + key + " → " + id);
            max = Math.max(max, id);
        }
        if (max < 0) throw new PackException(".schem 的调色板是空的");
        var palette = new StateEntry[max + 1];
        for (var key : tag.keySet()) palette[tag.getIntOr(key, -1)] = StateEntry.parse(key);
        return palette;
    }
}
