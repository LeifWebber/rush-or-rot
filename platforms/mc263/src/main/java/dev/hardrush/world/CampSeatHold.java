package dev.hardrush.world;

import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.protection.LobbyInteractive;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.AbstractBedBlock;

/**
 * The camp seat or bed a body occupies, kept across a reset that stands every body up (issue #160): the next round's
 * profile reset ({@code PlayerProfiles.resetForNewRound}) and its snapshot stand a camp body up, so that no snapshot sits
 * on a seat; the live body then takes the same seat again, as if it had never left. Someone sitting on an assembly seat
 * at the end of a round so stays at the assembly, and prepares when the next round opens, like someone standing in it.
 * A seat taken meanwhile, gone or out of reach is simply not retaken.
 */
public record CampSeatHold(Entity vehicle, BlockPos bed) {
    private static final CampSeatHold NONE = new CampSeatHold(null, null);

    /**
     * What {@code player} occupies in the live camp now; nothing anywhere else. An altar seat (issue #161) is let go: a
     * new round has no monster to revive, and a body put back on it would only keep it from the next one.
     */
    public static CampSeatHold of(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level) || !LobbyWorld.isLobby(level)) return NONE;
        var lobby = LobbyWorld.open(level.getServer());
        var vehicle = player.getVehicle();
        if (vehicle != null && LobbyInteractive.seatType(vehicle))
            return lobby.seat(vehicle, LobbyFunction.ALTAR_PAD).isPresent() ? NONE : new CampSeatHold(vehicle, null);
        return player.getSleepingPos().filter(head -> lobby.seat(head, LobbyFunction.ALTAR_PAD).isEmpty())
                .map(head -> new CampSeatHold(null, head.immutable())).orElse(NONE);
    }

    /** Sits or lies {@code player} back down where it was, through vanilla's own riding and sleeping. */
    public void retake(ServerPlayer player) {
        if (!(player.level() instanceof ServerLevel level) || !LobbyWorld.isLobby(level) || player.isPassenger() || player.isSleeping()) return;
        if (vehicle != null) {
            if (!vehicle.isRemoved() && vehicle.level() == level) player.startRiding(vehicle);
            return;
        }
        if (bed == null) return;
        var state = level.getBlockState(bed);
        if (state.getBlock() instanceof AbstractBedBlock block && !state.getValue(AbstractBedBlock.OCCUPIED))
            player.startSleepInBed(block, state, block.getBedRule(level, bed), bed);
    }
}
