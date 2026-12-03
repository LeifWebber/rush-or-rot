package dev.hardrush.protection;

import dev.hardrush.player.PlayerProfiles;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;

/**
 * Server-thread protection for every input path. A protected level (the camp) is sealed as a whole:
 * formal round worlds use ordinary survival rules, including their spawn.
 */
public final class ProtectionRuntime {
    @FunctionalInterface
    public interface Access {
        boolean protectedLevel(ServerLevel level);
    }
    private static final Map<MinecraftServer, Access> BINDINGS = new IdentityHashMap<>();
    /** Re-entrant depth of {@link #ownedWrite} per level; only touched on the server thread. */
    private static final Map<ServerLevel, Integer> OWNED_WRITES = new IdentityHashMap<>();
    private static final Map<ServerPlayer, Long> SPECTATOR_FEEDBACK = new WeakHashMap<>();
    private ProtectionRuntime() {}

    public static void configure(MinecraftServer server, Access access) {
        BINDINGS.put(server, Objects.requireNonNull(access));
    }
    public static void unconfigure(MinecraftServer server) { BINDINGS.remove(server); }

    public static boolean protectedLevel(ServerLevel level) {
        var access = BINDINGS.get(level.getServer());
        return access != null && access.protectedLevel(level);
    }
    /**
     * Run a write the mod itself owns (e.g. the altar's glass) inside a protected level. Block updates that
     * the write triggers synchronously are covered; scheduled ticks they queue are not. Block destruction stays refused.
     */
    public static void ownedWrite(ServerLevel level, Runnable write) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("ownedWrite must run on the server thread");
        OWNED_WRITES.merge(level, 1, Integer::sum);
        try { write.run(); }
        finally { OWNED_WRITES.computeIfPresent(level, (l, depth) -> depth == 1 ? null : depth - 1); }
    }
    public static boolean ownedWriting(ServerLevel level) { return OWNED_WRITES.containsKey(level); }

    public static boolean protectedEntity(Entity entity) {
        return entity != null && entity.level() instanceof ServerLevel level && protectedLevel(level);
    }
    public static boolean rejectDamage(Entity victim, DamageSource source) {
        // Nobody dies in a workshop (/kill and the void included): a builder wears a borrowed lobby body (design 11.2).
        if (victim instanceof ServerPlayer && victim.level() instanceof ServerLevel level
                && dev.hardrush.world.LobbyDimension.isWorkshop(level)) return true;
        Entity direct = source.getDirectEntity();
        // A winner's honour rocket hurts nothing wherever it may fly: a workshop draft is no protected level, and a
        // builder's burst must not break the draft's stands and markers.
        if (dev.hardrush.lobby.CampHonours.campRocket(direct)) return true;
        if (protectedEntity(victim) || protectedEntity(direct)) return true;
        if (direct instanceof ProtectionOriginHolder holder && holder.hardrush$protectedOrigin()) return true;
        // A projectile retains launch-time permission even if its owner later returns to a protected area.
        return !(direct instanceof Projectile) && protectedEntity(source.getEntity());
    }
    public static boolean rejectEffect(LivingEntity target, MobEffectInstance effect, Entity source) {
        return !effect.getEffect().value().isBeneficial()
                && (protectedEntity(target) || protectedEntity(source)
                    || source instanceof ProtectionOriginHolder holder && holder.hardrush$protectedOrigin());
    }
    /** A plain right click on lobby decoration (door, button, lever...) that sealed levels let through to vanilla. */
    public static boolean interactiveClick(ServerPlayer player, net.minecraft.network.protocol.game.ServerboundUseItemOnPacket packet) {
        return !player.isShiftKeyDown() && rejectInteraction(player, player.level())
                && LobbyInteractive.manual(player.level().getBlockState(packet.hitResult().getBlockPos()));
    }
    public static boolean rejectInteraction(ServerPlayer player, ServerLevel level) {
        return protectedEntity(player) || protectedLevel(level);
    }
    public static void projectileCreated(Projectile projectile, Entity owner) {
        if (projectile instanceof ProtectionOriginHolder holder && protectedEntity(owner)) holder.hardrush$protectedOrigin(true);
    }
    /**
     * All movements, including passengers and teleport targets, use the administrative spectator and builder boundaries,
     * and the workshop drafts' door: only their builders and real operators come in from elsewhere.
     */
    public static boolean rejectMove(Entity entity, ServerLevel destination) {
        if (entity instanceof ServerPlayer player && (PlayerProfiles.rejectAdministrativeSpectatorMove(player, destination)
                || PlayerProfiles.rejectBuilderMove(player, destination) || PlayerProfiles.rejectDraftEntry(player, destination))) return true;
        for (var passenger : entity.getPassengers()) if (rejectMove(passenger, destination)) return true;
        return false;
    }
    public static boolean rejectPosition(Entity entity) {
        return entity.level() instanceof ServerLevel level && rejectMove(entity, level);
    }
    /** Network rejection always resynchronizes the client instead of allowing a predicted illegal position. */
    public static void correct(ServerPlayer player) {
        // Spectators may hover or occupy solid blocks; rejection must not require a survival landing.
        if (PlayerProfiles.isAdministrativeSpectator(player)) spectatorRejected(player);
        if (PlayerProfiles.building(player)) dev.hardrush.notice.Notices.refuse(player, "建造时只能留在本草稿 · 工坊工具箱里可以离开");
        player.stopRiding();
        player.resetFallDistance(); player.resetCurrentImpulseContext();
        player.setDeltaMovement(Vec3.ZERO);
        if (player.connection != null) player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
    }
    /** Explain the pull-back instead of a silent snap; the vault refusal plays at most once per two seconds. */
    private static void spectatorRejected(ServerPlayer player) {
        long now = System.nanoTime() / 1_000_000;
        dev.hardrush.lobby.LobbyInteractions.get(player.level().getServer()).ifPresent(router -> router.hints(player).offer("spectator",
                dev.hardrush.core.lobby.LobbyHints.Priority.RECOVERY, "管理旁观只能前往大厅与本轮世界", now + 2000));
        Long last = SPECTATOR_FEEDBACK.get(player);
        if (last != null && now - last < 2000 || player.connection == null) return;
        SPECTATOR_FEEDBACK.put(player, now);
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvents.VAULT_REJECT_REWARDED_PLAYER), net.minecraft.sounds.SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), 1, 1, 0));
    }
    /** A camp honour rocket flies its native course; its hits are handled where they happen (ProtectionProjectileMixin). */
    public static boolean rejectProjectilePath(Projectile projectile) {
        return protectedEntity(projectile) && !dev.hardrush.lobby.CampHonours.campRocket(projectile);
    }
}
