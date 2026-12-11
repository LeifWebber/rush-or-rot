package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.BoxFloor;
import java.util.Set;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * The world as a box search ({@link BoxFloor}) reads it: whether a block is one of the materials, chunk section by chunk
 * section. Each section of {@code area} is looked at once, up front: one that cannot hold a material (its palette has
 * none of them, {@code PalettedContainer.maybeHas}) is ruled out whole, so a search over a million cells reads only the
 * sections that may matter. Reads agree with {@code Level.getBlockState}: an all-air section reads as air throughout,
 * a section outside the build height as void air. A column whose chunk {@link Columns} does not give reads as nothing
 * and makes the cubes {@link #partial}.
 */
final class MaterialCubes implements BoxFloor.Materials {
    /** The world's chunk columns. */
    interface Columns {
        /** The sections of chunk column {@code (cx, cz)}, lowest first, or null when it is not loaded. */
        LevelChunkSection[] sections(int cx, int cz);
        /** The section y of {@code sections[0]}. */
        int minSectionY();
    }

    private final Set<Block> blocks;
    private final int minCx, minCy, minCz, sizeY, sizeZ;
    /** Per section of the area: the section to read; a state every block of it has, when that is a material; or null when nothing in it matches. */
    private final Object[] cubes;
    private final boolean partial;

    /** {@code area}: the cells the search may ask about, such as {@link BoxFloor#searched(Box, Box)}. */
    MaterialCubes(Columns world, Box area, Set<Block> blocks) {
        this.blocks = blocks;
        minCx = area.min().x() >> 4; minCy = area.min().y() >> 4; minCz = area.min().z() >> 4;
        int sizeX = (area.max().x() >> 4) - minCx + 1;
        sizeY = (area.max().y() >> 4) - minCy + 1;
        sizeZ = (area.max().z() >> 4) - minCz + 1;
        cubes = new Object[sizeX * sizeY * sizeZ];
        var air = blocks.contains(Blocks.AIR) ? Blocks.AIR.defaultBlockState() : null;
        var voidAir = blocks.contains(Blocks.VOID_AIR) ? Blocks.VOID_AIR.defaultBlockState() : null;
        boolean unloaded = false;
        for (int i = 0; i < sizeX; i++)
            for (int k = 0; k < sizeZ; k++) {
                var sections = world.sections(minCx + i, minCz + k);
                if (sections == null) {
                    unloaded = true;
                    continue;
                }
                for (int j = 0; j < sizeY; j++) {
                    int index = minCy + j - world.minSectionY();
                    Object cube;
                    if (index < 0 || index >= sections.length) cube = voidAir;
                    else if (sections[index].hasOnlyAir()) cube = air;
                    else cube = sections[index].getStates().maybeHas(this::material) ? sections[index] : null;
                    cubes[(i * sizeY + j) * sizeZ + k] = cube;
                }
            }
        partial = unloaded;
    }

    /** Whether some column of the area was not loaded, so it read as holding nothing. */
    boolean partial() { return partial; }

    @Override public boolean mayMatch(int cx, int cy, int cz) { return cube(cx, cy, cz) != null; }

    @Override public boolean matches(int x, int y, int z) {
        var cube = cube(x >> 4, y >> 4, z >> 4);
        if (cube instanceof LevelChunkSection section) return material(section.getBlockState(x & 15, y & 15, z & 15));
        return cube != null;
    }

    private Object cube(int cx, int cy, int cz) { return cubes[((cx - minCx) * sizeY + cy - minCy) * sizeZ + cz - minCz]; }
    private boolean material(BlockState state) { return blocks.contains(state.getBlock()); }
}
