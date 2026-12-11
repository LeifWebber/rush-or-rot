package dev.rushorrot.monster;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * How a deployed monster player takes part in the humans' sleep. It is a monster, not a sleeper: it never counts
 * toward the players a night skip waits for, and a living one near a bed keeps a human from resting exactly as a
 * native monster does ("You may not rest now; there are monsters nearby"). The sleep status overlay still reaches it,
 * as it reaches every player in the level.
 */
public final class MonsterRest {
    /** 26.3 {@code ServerPlayer.startSleepInBed}: monsters within 8 blocks across and 5 up or down of the bed. */
    private static final double HORIZONTAL_RANGE = 8.0;
    private static final double VERTICAL_RANGE = 5.0;

    private MonsterRest() {}

    /** Whether {@code player} stays out of the level's sleep count, as a spectator does. */
    public static boolean sitsOut(ServerPlayer player) { return MonsterRoles.isMonster(player); }

    /** Whether a living monster player close to the bed at {@code bed} keeps {@code sleeper} awake. */
    public static boolean disturbs(ServerPlayer sleeper, BlockPos bed) {
        var center = Vec3.atBottomCenterOf(bed);
        var area = new AABB(center.x() - HORIZONTAL_RANGE, center.y() - VERTICAL_RANGE, center.z() - HORIZONTAL_RANGE,
                center.x() + HORIZONTAL_RANGE, center.y() + VERTICAL_RANGE, center.z() + HORIZONTAL_RANGE);
        for (var player : sleeper.level().players()) {
            if (player != sleeper && player.isAlive() && !player.isSpectator() && MonsterRoles.isMonster(player)
                    && player.getBoundingBox().intersects(area)) return true;
        }
        return false;
    }

    /**
     * Recounts the level's sleepers after {@code player} became or stopped being a monster in place. The level only
     * recounts when a player arrives, leaves or lies down, so without this a body that turned after arriving would
     * keep counting until the next of those.
     */
    static void recount(ServerPlayer player) {
        if (player.level() instanceof ServerLevel level) level.updateSleepingPlayerList();
    }
}
