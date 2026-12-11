package dev.rushorrot.gametest;

import dev.rushorrot.world.LobbyWorld;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/** Spatial player inputs (circle, altar) that stand in for a real client walking around the camp. Not a production API. */
final class SpatialInputFixtures {
    /** Quarantine intentionally keeps the circle inert; standing in it never starts admission. */
    static void closedAssembly(ServerPlayer player) {
        var lobby = LobbyWorld.open(player.level().getServer());
        if (!lobby.ready()) throw new AssertionError("Recovered shared camp is not ready");
        var marker = LobbyPlanFixtures.sentinel(player.level().getServer());
        if (!lobby.ready() || lobby.placedTiles() != 0
                || !lobby.holdingLevel().getBlockState(marker).is(net.minecraft.world.level.block.Blocks.LAPIS_BLOCK))
            throw new AssertionError("Recovered shared camp was rebuilt or lost its native terrain sentinel");
        var origin = player.position();
        standInAssembly(player);
        if (dev.rushorrot.lobby.HumanEntry.guiding(player)) throw new AssertionError("Quarantine started mid-round admission");
        move(player, origin);
    }
    /** Stand in the circle and run one entry tick so its effect is observable synchronously. */
    static void standInAssembly(ServerPlayer player) {
        move(player, LobbyPlanFixtures.inAssembly(player.level().getServer()));
        dev.rushorrot.lobby.HumanEntry.tick(player.level().getServer());
    }
    /**
     * Walk into the circle without ticking entry: before the start this registers and readies the player,
     * mid-round it begins the portal-delay admission. The production tick observes the new position.
     */
    static void enterAssembly(ServerPlayer player) {
        move(player, LobbyPlanFixtures.inAssembly(player.level().getServer()));
    }
    /** Stand on the altar's north-west gold cell; the rite submits after the portal delay. */
    static void standOnAltar(ServerPlayer player) {
        move(player, LobbyPlanFixtures.onAltar(player.level().getServer()));
    }
    private static void move(ServerPlayer player, Vec3 pos) {
        player.teleportTo(LobbyWorld.open(player.level().getServer()).holdingLevel(), pos.x, pos.y, pos.z, java.util.Set.of(), 0, 0, true);
        // The enclosing fixture acknowledges actual outbound teleport IDs each tick.
    }
    private SpatialInputFixtures() {}
}
