package dev.rushorrot.world;

import java.util.Optional;
import net.fabricmc.fabric.api.entity.event.v1.EntitySleepEvents;
import net.fabricmc.fabric.api.util.EventResult;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.attribute.EnvironmentAttributeLayer;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.Level;

/**
 * The camp's beds (issue #159): a place to lie down a while, not a night's sleep. In the live camp only
 * ({@link LobbyWorld#isLobby}; never a workshop draft, a pack being installed or any other lobby dimension, whose beds
 * stay vanilla):
 * <ul>
 * <li>a bed (or straw bed) takes a sleeper at any hour, sets no respawn point, is not destroyed, and does not wake its
 * sleeper at daybreak: 26.3 reads all of that from the {@code gameplay/bed_rule} environment attributes, which
 * {@link LobbyLevel} lays this rule over ({@link #layer});</li>
 * <li>nobody counts toward the level's sleepers ({@link #sitsOut}), so a camp full of sleepers neither skips the night
 * (the pack decides the camp's time) nor wakes everyone at once, and no "players sleeping" line appears;</li>
 * <li>nothing nearby counts as a monster keeping a sleeper awake.</li>
 * </ul>
 * Who may lie in which bed, and the bed's OCCUPIED flag under the camp's protection, belong to
 * {@link dev.rushorrot.protection.SeatAccess} and {@link dev.rushorrot.protection.LobbyInteractive}.
 */
public final class CampSleep {
    /** Any hour, never a respawn point, never destroyed on use or on leaving. No message: it never refuses. */
    static final BedRule RULE = new BedRule(BedRule.Rule.ALWAYS, BedRule.Rule.NEVER, false, false, Optional.empty());

    private CampSleep() {}

    public static void initialize() {
        EntitySleepEvents.ALLOW_NEARBY_MONSTERS.register((player, bed, vanilla) -> camp(player.level()) ? EventResult.ALLOW : EventResult.PASS);
    }

    /** Whether {@code level} is the live camp. */
    public static boolean camp(Level level) { return level instanceof ServerLevel server && LobbyWorld.isLobby(server); }

    /** Whether {@code player} stays out of its level's sleep count, as a spectator does (CampSleepStatusMixin). */
    public static boolean sitsOut(ServerPlayer player) { return camp(player.level()); }

    /**
     * Lays the camp's bed rule over both bed attributes of {@code level}'s environment. A lobby dimension becomes and
     * stops being the camp while it exists (an install, a switch to another pack), so the layer asks every time the
     * attribute is read rather than being baked in: a time-based layer is sampled once per tick (the level invalidates
     * its attribute cache each tick), which costs one lookup per tick and bed attribute.
     */
    static void layer(EnvironmentAttributeSystem.Builder builder, ServerLevel level) {
        EnvironmentAttributeLayer.TimeBased<BedRule> camp = (base, tick) -> camp(level) ? RULE : base;
        builder.addTimeBasedLayer(EnvironmentAttributes.BED_RULE, camp);
        builder.addTimeBasedLayer(EnvironmentAttributes.STRAW_BED_RULE, camp);
    }
}
