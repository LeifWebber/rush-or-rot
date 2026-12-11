package dev.rushorrot.revival;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * 遗落之地 (docs/plan/遗落之地.md): a human revived at the altar is handed a {@link WaypointCompass.Kind#FALLEN} compass
 * pointing at where the previous human life fell. It goes into the revived body as the revival builds it, with the
 * rest of that body, so it is written with the revival's snapshot and a full backpack never loses it.
 *
 * <p>Only the bridge from a death to the next revival is in memory; a restart in between costs that one compass.
 */
public final class FallenCompass {
    /** Landing within this many blocks (3D) of the spot, there is no way to find and no compass is granted. */
    static final int REACHED = 8;
    private record Mark(UUID round, int life, GlobalPos at) {}
    /**
     * Server → player → the latest human death not yet turned into a compass. One entry per player at most, checked
     * against the round and life when used, so another round's leftover is harmless and needs no sweep.
     */
    private static final Map<MinecraftServer, Map<UUID, Mark>> MARKS = new WeakHashMap<>();

    private FallenCompass() {}

    /**
     * A human's captured death in a round world: the spot the next revived life is pointed back to. A fall into the
     * void leaves nothing to go back for and a spot no one can reach, so it is not remembered.
     */
    public static void died(ServerPlayer player, UUID round, int life) {
        var marks = MARKS.computeIfAbsent(player.level().getServer(), s -> new HashMap<>());
        if (player.getBlockY() < player.level().getMinY()) { marks.remove(player.getUUID()); return; }
        var at = GlobalPos.of(player.level().dimension(), player.blockPosition());
        marks.put(player.getUUID(), new Mark(round, life, at));
    }

    /**
     * Server thread, while an altar revival builds {@code life}'s body, before it crosses to {@code landing} in
     * {@code level}: puts the compass to the previous life's death spot into the hotbar ({@link WaypointCompass#toHotbar}),
     * unless the landing is already within reach of it or the body already holds one to that spot. Whatever the compass
     * displaces and finds no room joins {@code leftovers}. A normal-mode native respawn never comes here, so it gets none.
     * The record stays until {@link #forget}, so a revival that fails to cross or to be written can still grant it on
     * its retry.
     */
    public static void give(ServerPlayer player, UUID round, int life, ServerLevel level, Vec3 landing, List<ItemStack> leftovers) {
        var marks = MARKS.get(player.level().getServer());
        var mark = marks == null ? null : marks.get(player.getUUID());
        if (mark == null || !mark.round.equals(round) || mark.life != life - 1) return;
        // Landing within reach of the spot: nothing to find the way to, and nothing to say.
        if (mark.at.dimension().equals(level.dimension()) && landing.distanceToSqr(Vec3.atBottomCenterOf(mark.at.pos())) <= REACHED * REACHED) return;
        if (WaypointCompass.holds(player, WaypointCompass.Kind.FALLEN, mark.at)) return;
        WaypointCompass.toHotbar(player, WaypointCompass.stack(WaypointCompass.Kind.FALLEN, player.getName().getString(), mark.at), leftovers);
    }

    /** Server thread, once the revived body is durably written: its death spot is turned into a compass, or never will be. */
    public static void forget(ServerPlayer player, UUID round, int life) {
        var marks = MARKS.get(player.level().getServer());
        var mark = marks == null ? null : marks.get(player.getUUID());
        if (mark != null && mark.round.equals(round) && mark.life == life - 1) marks.remove(player.getUUID());
    }
}
