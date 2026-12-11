package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Seat;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import java.util.Optional;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.phys.Vec3;

/**
 * Putting a player back at a function (issue #160): onto a free seat of it when there is one (sat on or lain in by the
 * server, as a right click would), else onto its zone landing, else nowhere. Only the assembly puts players back so
 * far ({@link Landing#RESTORE_READY}); nobody is ever put onto the altar's seats (issue #161), which only share the
 * wording of a full function and of getting up.
 */
final class SeatPlacement {
    /** Where the player ended up. */
    enum Outcome {
        /** Sitting on or lying in a free seat. */
        SEATED,
        /** On the function's zone landing. */
        ZONE,
        /** Not moved: every seat is taken and the function has no zone to land in. */
        FULL
    }

    private SeatPlacement() {}

    /** The assembly: a free seat first, then the restore landing. */
    static Outcome toAssembly(PlayerProfiles profiles, ServerPlayer player) {
        var lobby = LobbyWorld.open(player.level().getServer());
        for (var seat : lobby.plan().seats(LobbyFunction.ASSEMBLY))
            if (lobby.occupants(LobbyFunction.ASSEMBLY, seat) < seat.capacity() && take(profiles, lobby, player, LobbyFunction.ASSEMBLY, seat))
                return Outcome.SEATED;
        if (!lobby.safeLanding(Landing.RESTORE_READY)) return Outcome.FULL;
        profiles.placeInLobby(player, Landing.RESTORE_READY);
        return Outcome.ZONE;
    }

    /**
     * Moves {@code player} onto {@code seat} and seats it there through vanilla's own path (riding, sleeping): vanilla
     * keeps a full boat or an occupied bed for whoever holds it. False, with the player beside the seat, when vanilla
     * declines; an entity or bed that is gone is not even approached.
     */
    private static boolean take(PlayerProfiles profiles, LobbyWorld lobby, ServerPlayer player, LobbyFunction function, Seat seat) {
        return switch (seat) {
            case Seat.Ride ride -> {
                var entity = lobby.seatEntity(function, ride).orElse(null);
                if (entity == null) yield false;
                profiles.placeInLobby(player, entity.position(), entity.getYRot());
                yield player.startRiding(entity);
            }
            case Seat.Bed bed -> {
                var level = lobby.holdingLevel();
                var head = LobbyWorld.pos(bed.head());
                var state = level.getBlockState(head);
                if (!(state.getBlock() instanceof AbstractBedBlock block) || state.getValue(AbstractBedBlock.OCCUPIED)) yield false;
                // On top of the head half: within vanilla's reach of the bed, wherever its foot points.
                profiles.placeInLobby(player, Vec3.atBottomCenterOf(head).add(0, state.getCollisionShape(level, head).max(net.minecraft.core.Direction.Axis.Y), 0),
                        state.getValue(AbstractBedBlock.FACING).getOpposite().toYRot());
                yield player.startSleepInBed(block, state, block.getBedRule(level, head), head).right().isPresent();
            }
        };
    }

    /** Why nobody more can sit at {@code function}, worded for the action bar; empty while one of its seats has room. */
    static Optional<String> fullness(LobbyWorld lobby, LobbyFunction function) {
        var count = lobby.seatCount(function);
        if (!count.full()) return Optional.empty();
        return Optional.of("席位已满（已就座 " + count.seated() + " / 共 " + count.capacity() + " 席）"
                + (lobby.plan().zones(function).isEmpty() ? "" : " · 也可以" + (function == LobbyFunction.ALTAR_PAD ? "站上祭坛踏板" : "站进" + function.displayName())));
    }

    /** How to get off {@code seat}, as the action bar says it. */
    static String leave(Seat seat) { return seat instanceof Seat.Bed ? "点击“离开床”" : "潜行起身"; }
    /** Staying put on {@code seat}: 继续躺着, 继续坐着. */
    static String stay(Seat seat) { return seat instanceof Seat.Bed ? "继续躺着" : "继续坐着"; }
    /** Taking {@code seat}: 躺上, 坐上. */
    static String getOn(Seat seat) { return seat instanceof Seat.Bed ? "躺上" : "坐上"; }
}
