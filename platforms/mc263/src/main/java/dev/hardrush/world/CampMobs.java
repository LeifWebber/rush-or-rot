package dev.hardrush.world;

import dev.hardrush.core.lobby.plan.Box;
import java.util.ArrayList;
import java.util.Collection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The mobs a pack brings into the camp (TileSanitizer.MOBS) and how they stay part of it. The camp's protection does
 * the rest: they hurt nobody and nothing hurts them, they break, pick up and blow up nothing, sit in no seat and lie in
 * no bed (protection mixins); peaceful keeps them from taking a player for a target, and none of them leaves for want
 * of players or for peaceful (LobbyMobsMixin).
 * <ul>
 * <li>Installing gives each one the spot it was placed at as its vanilla home ({@code Mob.setHomeTo}), within
 * {@link #HOME_RADIUS}: a zombie in the graveyard strolls about the graveyard, not the whole camp. Saved with the mob.
 * A mob tied to a fence gets its knot as its home instead, when vanilla rebuilds the leash
 * ({@code PathfinderMob.whenLeashedTo}).</li>
 * <li>One that leaves the camp as a player would ({@link LobbyWorld.Stray}: a bat flying off, a mob walking over an edge)
 * is put back at its home; it cannot die there, so it would fall or fly forever otherwise. One without a home (a vex an
 * evoker summoned) goes.</li>
 * </ul>
 */
public final class CampMobs {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-lobby");
    /** How far from its spot a mob strolls (vanilla's home restriction, which its random walks keep to). */
    public static final int HOME_RADIUS = 8;
    /** How often the camp looks for mobs that have left it, in ticks. */
    static final int RESCUE_INTERVAL = 20;

    private CampMobs() {}

    /** Gives every mob among {@code placed} (riders included) its spot as its home. Before the dimension is the camp. */
    public static void settle(Collection<? extends Entity> placed) {
        for (var entity : placed) if (entity instanceof Mob mob) mob.setHomeTo(mob.blockPosition(), HOME_RADIUS);
    }

    /** Puts every mob that has left the camp back at its home. Riders go with their vehicle. */
    public static void rescue(ServerLevel level, Box bounds) {
        var astray = new ArrayList<Mob>();
        for (var entity : level.getAllEntities())
            if (entity instanceof Mob mob && mob.isAlive() && !mob.isPassenger() && LobbyWorld.Stray.of(mob, bounds) != LobbyWorld.Stray.NO) astray.add(mob);
        for (var mob : astray) {
            if (!mob.hasHome()) {
                LOGGER.info("{} 离开了大厅，它没有家，已移除", mob.getType().getDescriptionId());
                mob.discard();
                continue;
            }
            var home = mob.getHomePosition();
            mob.setDeltaMovement(Vec3.ZERO);
            mob.resetFallDistance();
            mob.teleportTo(home.getX() + .5, home.getY(), home.getZ() + .5);
            mob.getNavigation().stop();
            LOGGER.info("{} 离开了大厅，送回 {}", mob.getType().getDescriptionId(), home.toShortString());
        }
    }
}
