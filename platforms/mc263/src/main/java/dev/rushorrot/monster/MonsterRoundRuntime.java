package dev.rushorrot.monster;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.slf4j.LoggerFactory;

/** Formal body admission and durable skill reservations. All callbacks run on the server thread. */
public final class MonsterRoundRuntime {
    private record Binding(RoundSession session, PlayerProfiles profiles,
                           Supplier<RoundWorldBundle> worlds, Set<UUID> casting) {}
    private static final Map<MinecraftServer, Binding> BINDINGS = new IdentityHashMap<>();
    private MonsterRoundRuntime() {}

    public static void configure(MinecraftServer server, RoundSession session, PlayerProfiles profiles,
                                 Supplier<RoundWorldBundle> worlds) {
        BINDINGS.put(server, new Binding(session, profiles, worlds, new HashSet<>()));
    }
    public static void unconfigure(MinecraftServer server) { BINDINGS.remove(server); }
    public static Optional<RulesConfig> rules(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b == null ? Optional.empty() : b.session.snapshot()
                .filter(r -> r.participants().containsKey(player.getUUID())).map(RoundSnapshot::rules);
    }
    /** The committed kit of this deployment; empty outside a formal sortie or a coin round. */
    public static dev.rushorrot.core.round.MonsterWallet sortieKit(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED || !dev.rushorrot.core.round.MonsterCoins.enabled(r.rules())
                ? dev.rushorrot.core.round.MonsterWallet.EMPTY : p.wallet();
    }
    /**
     * The tier this deployment's kit and skills are issued for (docs/plan/悬赏分档与追猎强度.md §5): the stars of the
     * human it was sent onto, lowered when it resumed a pause onto a weaker one. An outing with no personal hunt reads 1.
     */
    public static int sortieTier(ServerPlayer player) { return dev.rushorrot.core.round.HuntPressure.tier(committedTier(player)); }

    /**
     * The committed tier as the round stores it: 0 for an outing with no personal hunt, as in rounds saved before tiers.
     * Skill cooldowns read this one, exactly as the engine's reservation does.
     */
    public static int committedTier(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED ? 0 : p.sortie().tier();
    }
    /** The parked body this deployment resumes, or empty when the sortie starts afresh. */
    public static String parkedBody(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || p.role() != ParticipantRole.MONSTER_DEPLOYED ? "" : p.wallet().parked();
    }
    /** Milli-levels this deployed body is worth now; empty outside a formal sortie or a worth round. */
    public static OptionalInt worth(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b == null ? OptionalInt.empty() : b.session.monsterWorth(player.getUUID());
    }
    public static String identity(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null ? "prototype:" + player.getUUID() : r.roundId() + ":" + p.lifeSequence() + ":" + p.monsterDeploymentSequence();
    }
    /**
     * Whether this monster's body may act in the world now: skills, attacks, mining, pickups, its inventory. A formal
     * sortie acts while the race is live, in the rescue as much as in the challenge (the engine accepts every monster
     * action in both); an expired rescue locks the competition, and so does anything else that freezes it.
     */
    public static boolean canAct(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        if (r == null || !r.participants().containsKey(player.getUUID())) return true;
        var p = r.participants().get(player.getUUID());
        var worlds = b.worlds.get();
        // The winner's celebration keeps a gathered monster's form and skills; nothing it does is recorded.
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player)) {
            return p.role() == ParticipantRole.MONSTER_DEPLOYED && player.isAlive() && !player.isSpectator()
                    && !PlayerProfiles.isLocked(player) && b.profiles.isReady(p.id(), r)
                    && player.level().getServer().getPlayerList().getPlayer(p.id()) == player;
        }
        return b.session.state() == RoundSession.State.OPEN && !b.session.competitionLocked()
                && (r.phase() == RoundPhase.RUNNING || r.phase() == RoundPhase.RESCUE)
                && p.role() == ParticipantRole.MONSTER_DEPLOYED && p.online()
                && player.isAlive() && !player.isSpectator() && !PlayerProfiles.isLocked(player) && b.profiles.isReady(p.id(), r)
                && player.level().getServer().getPlayerList().getPlayer(p.id()) == player
                && worlds != null && worlds.ready()
                && (player.level() == worlds.level(Level.OVERWORLD) || player.level() == worlds.level(Level.NETHER)
                    || player.level() == worlds.level(Level.END));
    }
    public static boolean canSelect(ServerPlayer player, String kind) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        return p == null || canAct(player) && p.monsterRole().name().equalsIgnoreCase(kind);
    }
    public static long remaining(ServerPlayer player, MonsterSkill skill) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p != null && dev.rushorrot.celebration.CelebrationRuntime.arena(player)) {
            return dev.rushorrot.celebration.CelebrationRuntime.skillRemaining(player, skill);
        }
        return p == null ? -1 : p.monsterSkillRemainingMillis(skill, System.currentTimeMillis());
    }
    public static boolean casting(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b != null && b.casting.contains(player.getUUID());
    }
    /** Empty means standalone development tooling; otherwise the round's (or celebration's) remaining cooldown. */
    public static java.util.OptionalLong skillRemaining(ServerPlayer player, MonsterSkill skill) {
        var b = BINDINGS.get(player.level().getServer());
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null) return java.util.OptionalLong.empty();
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player))
            return java.util.OptionalLong.of(dev.rushorrot.celebration.CelebrationRuntime.skillRemaining(player, skill));
        return java.util.OptionalLong.of(p.monsterSkillRemainingMillis(skill, System.currentTimeMillis()));
    }
    /** Empty means standalone development tooling. A present result means the formal request was handled. */
    public static Optional<Boolean> cast(ServerPlayer player, MonsterSkill skill, BooleanSupplier effect) {
        var server = player.level().getServer();
        var b = BINDINGS.get(server);
        var r = b == null ? null : b.session.snapshot().orElse(null);
        var p = r == null ? null : r.participants().get(player.getUUID());
        if (p == null) return Optional.empty();
        if (dev.rushorrot.celebration.CelebrationRuntime.arena(player)) return Optional.of(castInCelebration(player, skill, effect));
        if (p.monsterSkillRemainingMillis(skill, System.currentTimeMillis()) > 0) return Optional.of(false);
        if (!canAct(player) || !b.casting.add(p.id())) return Optional.of(false);
        long now = System.currentTimeMillis();
        long previous = p.monsterSkillReadyAtMillis().getOrDefault(skill, 0L);
        var level = player.level();
        b.session.requestMonsterSkill(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(), skill, now, reply -> {
            if (BINDINGS.get(server) != b) return;
            if (!reply.success()) {
                b.casting.remove(p.id());
                dev.rushorrot.notice.Replies.refuse(player, reply, "现在不能施放技能"); return;
            }
            var latest = b.session.snapshot().orElseThrow();
            var identity = latest.participants().get(p.id());
            // Death, return, replacement, dimension change or a new round interrupts an admitted cast.
            if (!canAct(player) || !latest.roundId().equals(r.roundId()) || identity == null
                    || identity.lifeSequence() != p.lifeSequence()
                    || identity.monsterDeploymentSequence() != p.monsterDeploymentSequence()
                    || identity.monsterRole() != p.monsterRole()) {
                b.casting.remove(p.id()); return;
            }
            try {
                if (player.level() == level && effect.getAsBoolean()) { b.casting.remove(p.id()); return; }
            } catch (RuntimeException failure) {
                // An unknown partially-applied effect cannot safely be replayed or refunded.
                b.casting.remove(p.id());
                LoggerFactory.getLogger(MonsterRoundRuntime.class).error("Monster skill effect failed for " + p.id() + "/" + skill.id(), failure);
                dev.rushorrot.notice.Notices.hint(player, "技能施放失败，请联系管理员");
                dev.rushorrot.notice.Notices.operators(server, player.getScoreboardName() + " 的技能 " + skill.id() + " 执行异常，冷却未退回，详见日志");
                return;
            }
            // A prepared effect whose safe positions changed must not spend a skill cooldown.
            long consumed = identity.monsterSkillReadyAtMillis().getOrDefault(skill, 0L);
            b.session.requestMonsterSkillCancelled(r.roundId(), p.id(), p.lifeSequence(), p.monsterDeploymentSequence(),
                    skill, consumed, previous, cancelled -> {
                        b.casting.remove(p.id());
                        if (cancelled.success()) dev.rushorrot.notice.Notices.hint(player, "技能没有施放，冷却已退回");
                        else dev.rushorrot.notice.Replies.refuse(player, cancelled, "技能没有施放");
                    });
        });
        return Optional.of(true);
    }
    /** The round is already settled: run the effect directly with an in-memory cooldown, never a durable reservation. */
    private static boolean castInCelebration(ServerPlayer player, MonsterSkill skill, BooleanSupplier effect) {
        if (dev.rushorrot.celebration.CelebrationRuntime.skillRemaining(player, skill) > 0 || !canAct(player)) return false;
        try {
            if (!effect.getAsBoolean()) return false;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(MonsterRoundRuntime.class).error("Celebration monster skill failed for " + player.getUUID() + "/" + skill.id(), failure);
            dev.rushorrot.notice.Notices.hint(player, "技能施放失败，请联系管理员"); return false;
        }
        dev.rushorrot.celebration.CelebrationRuntime.consumeSkill(player, skill);
        return true;
    }
    /** Why {@link #cast} would refuse right now, worded for the player. */
    public static String skillRefusal(ServerPlayer player, MonsterSkill skill) {
        if (skillRemaining(player, skill).orElse(0) > 0) return "技能冷却中";
        var b = BINDINGS.get(player.level().getServer());
        if (b != null && b.casting.contains(player.getUUID()) || MonsterRoles.performingSkill(player)) return "已经在施放技能";
        return "现在不能施放技能";
    }
}
