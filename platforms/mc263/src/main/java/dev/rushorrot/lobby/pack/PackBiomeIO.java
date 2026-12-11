package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.PackBiomes;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * A pack's biomes (issue 146) between a world and the pack's {@code biomes.nbt}: {@link #capture} reads what
 * {@code /fillbiome} painted over the chunks a pack's blocks lie in, {@link #apply} paints it back. Cells are
 * Minecraft's own biome cells, read and written cell by cell: a block's biome near a cell edge is jittered by the
 * world seed, so copying by block would smear the edges.
 */
// TODO: [Refactor] Writing goes through 26.3's ChunkAccess.fillBiomesFromNoise as FillBiomeCommand does (the resolver
// hands back the chunk's own biome outside the box), without the command's volume limit. After a Minecraft upgrade
// compare with FillBiomeCommand.fill again.
public final class PackBiomeIO {
    /** The pack entry, gzip NBT like a tile. */
    public static final String ENTRY = "biomes.nbt";
    /** Biome cells along a chunk edge. */
    private static final int CELLS_PER_CHUNK = 16 / PackBiomes.CELL;

    private PackBiomeIO() {}

    /**
     * The biomes over the chunks {@code bounds} touches, for the dimension's whole height; null when all of it is the
     * default biome, which a pack then leaves out. The chunks must be loaded.
     */
    public static PackBiomes capture(ServerLevel level, Box bounds) {
        int chunkMinX = bounds.min().x() >> 4, chunkMaxX = bounds.max().x() >> 4, chunkMinZ = bounds.min().z() >> 4, chunkMaxZ = bounds.max().z() >> 4;
        int originX = chunkMinX * CELLS_PER_CHUNK, originZ = chunkMinZ * CELLS_PER_CHUNK, originY = level.getMinY() >> 2;
        int sizeX = (chunkMaxX - chunkMinX + 1) * CELLS_PER_CHUNK, sizeZ = (chunkMaxZ - chunkMinZ + 1) * CELLS_PER_CHUNK, sizeY = level.getHeight() >> 2;
        var ids = new String[sizeX * sizeY * sizeZ];
        // Holders are few and compared by identity far more cheaply than their ids are spelled out.
        var names = new java.util.IdentityHashMap<Holder<Biome>, String>();
        boolean plain = true;
        for (int cx = chunkMinX; cx <= chunkMaxX; cx++) {
            for (int cz = chunkMinZ; cz <= chunkMaxZ; cz++) {
                var chunk = level.getChunk(cx, cz);
                for (int y = 0; y < sizeY; y++) for (int dz = 0; dz < CELLS_PER_CHUNK; dz++) for (int dx = 0; dx < CELLS_PER_CHUNK; dx++) {
                    int x = cx * CELLS_PER_CHUNK + dx, z = cz * CELLS_PER_CHUNK + dz;
                    var id = names.computeIfAbsent(chunk.getNoiseBiome(x, originY + y, z),
                            holder -> holder.unwrapKey().map(key -> key.identifier().toString()).orElse(PackBiomes.DEFAULT_BIOME));
                    plain &= id.equals(PackBiomes.DEFAULT_BIOME);
                    ids[(y * sizeZ + (z - originZ)) * sizeX + (x - originX)] = id;
                }
            }
        }
        return plain ? null : PackBiomes.of(originX, originY, originZ, sizeX, sizeY, sizeZ, ids);
    }

    /**
     * Paints {@code biomes} into the world; its chunks must be loaded. A biome this server does not have (a datapack's,
     * a newer version's) becomes the default one; those ids are returned. Clients already watching the chunks are
     * sent the change.
     */
    public static List<String> apply(ServerLevel level, PackBiomes biomes) {
        var registry = level.registryAccess().lookupOrThrow(Registries.BIOME);
        Holder<Biome> standard = registry.get(Identifier.parse(PackBiomes.DEFAULT_BIOME)).orElseThrow();
        var unknown = new ArrayList<String>();
        var holders = new ArrayList<Holder<Biome>>();
        for (var id : biomes.palette()) {
            var parsed = Identifier.tryParse(id);
            var holder = parsed == null ? null : registry.get(parsed).orElse(null);
            if (holder == null) unknown.add(id);
            holders.add(holder == null ? standard : holder);
        }
        var indices = biomes.indices();
        var changed = new ArrayList<ChunkAccess>();
        int chunkMinX = Math.floorDiv(biomes.originX(), CELLS_PER_CHUNK), chunkMaxX = Math.floorDiv(biomes.originX() + biomes.sizeX() - 1, CELLS_PER_CHUNK);
        int chunkMinZ = Math.floorDiv(biomes.originZ(), CELLS_PER_CHUNK), chunkMaxZ = Math.floorDiv(biomes.originZ() + biomes.sizeZ() - 1, CELLS_PER_CHUNK);
        for (int cx = chunkMinX; cx <= chunkMaxX; cx++) {
            for (int cz = chunkMinZ; cz <= chunkMaxZ; cz++) {
                var chunk = level.getChunk(cx, cz);
                chunk.fillBiomesFromNoise((x, y, z) -> biomes.contains(x, y, z) ? holders.get(indices[biomes.index(x, y, z)]) : chunk.getNoiseBiome(x, y, z));
                chunk.markUnsaved();
                changed.add(chunk);
            }
        }
        level.getChunkSource().chunkMap.resendBiomesForChunks(changed);
        return List.copyOf(unknown);
    }

    static CompoundTag toNbt(PackBiomes biomes) {
        var tag = new CompoundTag();
        tag.putIntArray("origin", new int[]{biomes.originX(), biomes.originY(), biomes.originZ()});
        tag.putIntArray("size", new int[]{biomes.sizeX(), biomes.sizeY(), biomes.sizeZ()});
        var palette = new ListTag();
        for (var id : biomes.palette()) palette.add(StringTag.valueOf(id));
        tag.put("palette", palette);
        tag.putIntArray("runs", biomes.runs());
        return tag;
    }

    /** The entry as written, checked against the pack's bounds ({@link PackBiomes#problems}). */
    static PackBiomes fromNbt(CompoundTag tag, Box bounds) throws PackException {
        var origin = tag.getIntArray("origin").orElse(null);
        var size = tag.getIntArray("size").orElse(null);
        var runs = tag.getIntArray("runs").orElse(null);
        var list = tag.getList("palette").orElse(null);
        if (origin == null || origin.length != 3 || size == null || size.length != 3 || runs == null || list == null
                || list.size() > PackBiomes.MAX_PALETTE) throw new PackException(ENTRY + " 格式错误");
        var palette = new ArrayList<String>();
        for (int i = 0; i < list.size(); i++) {
            var id = list.getString(i).orElse(null);
            if (id == null) throw new PackException(ENTRY + " 格式错误");
            palette.add(id);
        }
        var biomes = new PackBiomes(origin[0], origin[1], origin[2], size[0], size[1], size[2], palette, runs);
        var problems = biomes.problems(bounds);
        if (!problems.isEmpty()) throw new PackException(ENTRY + "：" + String.join("；", problems));
        return biomes;
    }
}
