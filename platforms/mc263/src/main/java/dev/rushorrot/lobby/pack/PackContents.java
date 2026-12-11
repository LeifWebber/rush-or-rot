package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.PackBiomes;
import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.PackMaps;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;

/**
 * A pack as read from disk: neither upgraded nor sanitized. Tiles are structure template NBT with block positions
 * relative to the tile origin, iterated in {@link TileKey#ORDER}. {@code environment} is never null (a pack without
 * one has the default); {@code biomes} is null when the pack carries none, which means the default biome everywhere;
 * {@code maps} is null when it carries no map pictures. A framed map in a tile names a sheet of {@code maps} by index,
 * which nothing has checked yet.
 */
public record PackContents(PackManifest manifest, LobbyPlan plan, PackEnvironment environment, PackBiomes biomes, PackMaps maps, Map<TileKey, CompoundTag> tiles) {
    public PackContents {
        var sorted = new LinkedHashMap<TileKey, CompoundTag>();
        for (var k : tiles.keySet().stream().sorted(TileKey.ORDER).toList()) sorted.put(k, tiles.get(k));
        tiles = Collections.unmodifiableMap(sorted);
    }
}
