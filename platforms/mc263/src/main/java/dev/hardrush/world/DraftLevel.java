package dev.hardrush.world;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * A workshop draft's dimension (issue 145): a {@link LobbyLevel} its builders may change, with the 2 levels they hold
 * there ({@code permission/DraftCommandScope}) and the toolbox's environment page. Publishing writes its time, weather
 * and biomes into the pack ({@link LobbyEnvironment#capture}); its difficulty and game rules stay with the draft.
 */
public final class DraftLevel extends LobbyLevel {
    DraftLevel(MinecraftServer server, ResourceKey<Level> key, RuntimeLevelConfig config, Style style) {
        super(server, key, config, style);
    }
}
