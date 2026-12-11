package dev.rushorrot.lobby.pack.imports;

import dev.rushorrot.lobby.pack.PackException;
import java.util.ArrayList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** Vanilla structure template ({@code .nbt}). */
final class NbtStructureReader {
    private NbtStructureReader() {}

    static ImportedStructure read(CompoundTag root, ImportLimits limits) throws PackException {
        int dataVersion = root.getIntOr("DataVersion", 0);
        StructureImports.checkDataVersion(dataVersion, limits);
        var size = root.getListOrEmpty("size");
        if (size.size() != 3) throw new PackException("结构文件缺少 size");
        int sx = size.getIntOr(0, 0), sy = size.getIntOr(1, 0), sz = size.getIntOr(2, 0);
        StructureImports.checkSize(limits, sx, sy, sz);

        ListTag palette = root.getList("palette").orElse(null);
        if (palette == null) {
            // Several palettes (shipwreck variants) share block indices; the first is the base one.
            for (var candidate : root.getListOrEmpty("palettes")) {
                if (candidate instanceof ListTag list) { palette = list; break; }
            }
        }
        if (palette == null) throw new PackException("结构文件缺少调色板（palette）");
        var states = new StateEntry[palette.size()];
        for (int i = 0; i < states.length; i++) states[i] = StateEntry.fromTag(palette.getCompoundOrEmpty(i));

        var assembler = new TileAssembler(dataVersion, ImportLimits.MAX_BLOCKS);
        for (var tag : root.getListOrEmpty("blocks")) {
            if (!(tag instanceof CompoundTag block)) throw new PackException("结构文件的方块列表格式不对");
            var pos = block.getListOrEmpty("pos");
            int x = pos.getIntOr(0, -1), y = pos.getIntOr(1, -1), z = pos.getIntOr(2, -1);
            if (pos.size() != 3 || x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz)
                throw new PackException("结构文件里有方块坐标超出尺寸：" + x + "," + y + "," + z);
            int state = block.getIntOr("state", -1);
            if (state < 0 || state >= states.length) throw new PackException("结构文件的方块引用了不存在的调色板项：" + state);
            if (states[state].skipped()) continue;
            assembler.put(x, y, z, states[state]);
            block.getCompound("nbt").ifPresent(nbt -> assembler.setBlockEntity(x, y, z, nbt.copy()));
        }
        // {pos, blockPos, nbt}: pos and blockPos are relative to the template's corner, nbt holds the world it was saved
        // from. blockPos is where StructureTemplate.fillEntityList says the entity is: a painting's block it hangs from.
        var entities = new FileEntities(assembler, sx, sy, sz);
        for (var tag : root.getListOrEmpty("entities")) {
            var entity = tag instanceof CompoundTag c ? c : null;
            var pos = entity == null ? new ListTag() : entity.getListOrEmpty("pos");
            var nbt = entity == null ? null : entity.getCompound("nbt").orElse(null);
            if (pos.size() != 3 || nbt == null) { entities.drop(); continue; }
            var cell = entity.getListOrEmpty("blockPos");
            var hangsAt = cell.size() == 3 && cell.getInt(0).isPresent() && cell.getInt(1).isPresent() && cell.getInt(2).isPresent()
                    ? new int[] {cell.getIntOr(0, 0), cell.getIntOr(1, 0), cell.getIntOr(2, 0)} : null;
            entities.add(pos.getDoubleOr(0, Double.NaN), pos.getDoubleOr(1, Double.NaN), pos.getDoubleOr(2, Double.NaN), nbt, hangsAt);
        }
        var notes = new ArrayList<String>();
        entities.note(notes);
        return new ImportedStructure(dataVersion, sx, sy, sz, assembler.build(), notes);
    }
}
