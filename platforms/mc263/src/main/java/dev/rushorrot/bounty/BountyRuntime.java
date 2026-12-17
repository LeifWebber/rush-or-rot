package dev.rushorrot.bounty;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.player.mixin.PlayerAdvancementProfileAccessor;
import dev.rushorrot.round.RoundSession;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * The bounty board's live side: native advancements feed each human life's threat, the TAB footer shows a
 * human its own stars, and the turning points of the board are told on the action bar. Notice state is kept in
 * memory only; after a restart the current board is the baseline and nothing is told late.
 */
public final class BountyRuntime {
    private static final int RECONCILE_TICKS = 100;
    private static final long TIER_NOTICE_MILLIS = 30_000;
    private static final long LEADER_NOTICE_MILLIS = 60_000;

    /** What one human life was last told. */
    private static final class Seen {
        final int life;
        int stars;
        boolean leader;
        int monsterKills;
        int humanKillPoints;
        int milestones;
        int lock;
        /** The fate totems held when last seen: a star change they alone made is taken silently. */
        int totems;
        final Set<Integer> lowTiersTold = new HashSet<>();
        final Map<Integer, Long> toldAt = new HashMap<>();
        Seen(int life) { this.life = life; }

        void record(HumanThreat threat, int totems) {
            monsterKills = threat.monsterKills(); humanKillPoints = threat.humanKillPoints(); milestones = threat.milestones().size();
            lock = threat.lockedStars(); this.totems = totems;
        }

        /** What the human did since last seen that raised its threat, as the lead of a star notice. */
        String reason(HumanThreat threat) {
            if (threat.humanKillPoints() > humanKillPoints) return "击杀了人类 · ";
            if (threat.monsterKills() > monsterKills) return "击杀了怪物 · ";
            return threat.milestones().size() > milestones ? "取得新进度 · " : "";
        }
    }

    /** What the board reads from and reports to: the round session, or a test's script. */
    public interface Board {
        /** {@link RoundSession#view}. */
        Optional<RoundSnapshot> view();
        /** {@link RoundSession#threatMilestone}. */
        void threatMilestone(UUID roundId, UUID playerId, int lifeSequence, String advancement);
    }

    private static final class Binding {
        final Board session;
        UUID round;
        final Map<UUID, Seen> seen = new HashMap<>();
        Set<UUID> leaders;
        final Map<UUID, Long> leaderToldAt = new HashMap<>();
        /** Humans whose rise to the top bounty another line has just told ({@link #takeLeaderNotice}). */
        final Set<UUID> leaderTold = new HashSet<>();
        Binding(Board session) { this.session = session; }
    }

    private static final Map<MinecraftServer, Binding> BINDINGS = new IdentityHashMap<>();

    private BountyRuntime() {}

    public static void configure(MinecraftServer server, RoundSession session) {
        configure(server, new Board() {
            @Override public Optional<RoundSnapshot> view() { return session.view(); }
            @Override public void threatMilestone(UUID roundId, UUID playerId, int lifeSequence, String advancement) {
                session.threatMilestone(roundId, playerId, lifeSequence, advancement);
            }
        });
    }

    public static void configure(MinecraftServer server, Board board) { BINDINGS.put(server, new Binding(board)); }

    /**
     * The top-bounty notice of {@code player}'s {@code life}, about to be told inside another line given the same moment
     * the life becomes the top bounty (a fate totem's gain, {@code TotemHerald}), which the notice would otherwise push
     * off the action bar. True when the caller is to say it: the board last saw this life below the top and the notice
     * is no repeat within its interval; its sound then plays here. Either way the board's next look takes the new top
     * bounty silently. False when the board has not seen this life yet: nothing is told then, here or by the board,
     * which takes a life it first sees as its baseline.
     */
    public static boolean takeLeaderNotice(ServerPlayer player, int life) {
        var binding = BINDINGS.get(player.level().getServer());
        var seen = binding == null ? null : binding.seen.get(player.getUUID());
        if (seen == null || seen.life != life || seen.leader) return false;
        binding.leaderTold.add(player.getUUID());
        if (!worthRepeating(seen, LEADER_NOTICE, System.nanoTime() / 1_000_000)) return false;
        leaderSound(player);
        return true;
    }

    private static void leaderSound(ServerPlayer player) {
        player.connection.send(new ClientboundSoundPacket(net.minecraft.core.Holder.direct(SoundEvents.APPLY_EFFECT_BAD_OMEN), SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), 1, 1, player.getRandom().nextLong()));
    }
    public static void close(MinecraftServer server) { BINDINGS.remove(server); }

    /** Called at native award RETURN; only the completing criterion of a scored milestone reaches the session. */
    public static void advancementAwarded(ServerPlayer player, AdvancementHolder holder, boolean changed) {
        if (!changed || !Bounty.MILESTONES.containsKey(holder.id().toString())
                || !player.getAdvancements().getOrStartProgress(holder).isDone()) return;
        report(player, holder.id().toString());
    }

    private static void report(ServerPlayer player, String advancement) {
        var binding = BINDINGS.get(player.level().getServer());
        if (binding == null || PlayerProfiles.isLocked(player) || !player.isAlive()) return;
        var round = binding.session.view().orElse(null);
        var participant = round == null ? null : round.participants().get(player.getUUID());
        if (participant == null || !participant.online() || participant.role() != ParticipantRole.HUMAN_ACTIVE) return;
        binding.session.threatMilestone(round.roundId(), player.getUUID(), participant.lifeSequence(), advancement);
    }

    public static void tick(MinecraftServer server, RoundSnapshot round) {
        var binding = BINDINGS.get(server);
        if (binding == null) return;
        if (!round.roundId().equals(binding.round)) {
            binding.round = round.roundId(); binding.seen.clear(); binding.leaders = null; binding.leaderToldAt.clear();
            binding.leaderTold.clear();
        }
        if (round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) { binding.leaderTold.clear(); return; }
        // A milestone event lost to a crash or a refused write is found again on the player's own progress.
        if (server.getTickCount() % RECONCILE_TICKS == 0) reconcile(server, binding, round);
        var standings = Bounty.standings(round.rules(), round.participants());
        long now = System.nanoTime() / 1_000_000;
        tellHumans(server, round, binding, standings, now);
        tellCamp(server, round, binding, standings, now);
    }

    /** Only milestones this life has completed but not yet scored are reported, against the tick's own snapshot. */
    private static void reconcile(MinecraftServer server, Binding binding, RoundSnapshot round) {
        for (var player : server.getPlayerList().getPlayers()) {
            var participant = round.participants().get(player.getUUID());
            if (participant == null || !participant.online() || participant.role() != ParticipantRole.HUMAN_ACTIVE
                    || PlayerProfiles.isLocked(player) || !player.isAlive()) continue;
            var counted = participant.threat().forLife(participant.lifeSequence()).milestones();
            var progress = ((PlayerAdvancementProfileAccessor) player.getAdvancements()).ror$progress();
            progress.forEach((holder, done) -> {
                String id = holder.id().toString();
                if (done.isDone() && Bounty.MILESTONES.containsKey(id) && !counted.contains(id))
                    binding.session.threatMilestone(round.roundId(), player.getUUID(), participant.lifeSequence(), id);
            });
        }
    }

    private static void tellHumans(MinecraftServer server, RoundSnapshot round, Binding binding,
                                   Map<UUID, Bounty.Standing> standings, long now) {
        binding.seen.keySet().removeIf(id -> !standings.containsKey(id));
        standings.forEach((id, standing) -> {
            var participant = round.participants().get(id);
            var threat = participant.threat().forLife(participant.lifeSequence());
            var seen = binding.seen.get(id);
            if (seen == null || seen.life != participant.lifeSequence()) {
                // A new life, or a restart: the board as it stands is the baseline.
                seen = new Seen(participant.lifeSequence());
                seen.stars = standing.stars(); seen.leader = standing.leader();
                seen.record(threat, participant.revivalCharges());
                binding.seen.put(id, seen);
                return;
            }
            var player = server.getPlayerList().getPlayer(id);
            boolean listening = player != null && participant.online() && !PlayerProfiles.isLocked(player);
            String reason = seen.reason(threat);
            // An administrator's lock is told by the command itself; the board only takes it as the new baseline.
            boolean relocked = threat.lockedStars() != seen.lock;
            // Totems gained or lost move the stars too (docs/plan/命运图腾与下界要塞.md 2); that change is the totem's own
            // notice to tell, so a rise is told only when the life's score would have made it with the totems last seen.
            // The stars told are the real ones, the bonus included.
            boolean scored = Bounty.starsHolding(round.rules(), participant, seen.totems) > seen.stars;
            // Already told inside the line of what made it (takeLeaderNotice).
            boolean leaderTold = binding.leaderTold.contains(id);
            if (listening) {
                if (standing.leader() && !seen.leader) {
                    // Becoming the top bounty again within the interval (a rival dropping in and out) stays quiet.
                    if (!leaderTold && worthRepeating(seen, LEADER_NOTICE, now)) {
                        Notices.hint(player, "你成为了" + Notices.key("头号悬赏") + "，怪物会优先盯上你");
                        leaderSound(player);
                    }
                } else if (!standing.leader() && seen.leader) {
                    Notices.hint(player, "你不再是头号悬赏");
                } else if (!relocked && scored && standing.stars() > seen.stars && tierWorthTelling(seen, standing.stars(), now)) {
                    Notices.hint(player, reason + "悬赏升至 " + Notices.key(Bounty.starText(standing.stars())));
                }
            }
            seen.stars = standing.stars(); seen.leader = standing.leader();
            seen.record(threat, participant.revivalCharges());
        });
        binding.leaderTold.clear();
    }

    /** Four and five stars are told on every entry; two and three once per life. Any tier waits 30 seconds to repeat. */
    private static boolean tierWorthTelling(Seen seen, int stars, long now) {
        if (stars < 2) return false;
        if (stars <= 3 && !seen.lowTiersTold.add(stars)) return false;
        return worthRepeating(seen, stars, now);
    }

    /** The top-bounty notice shares the tier notices' bookkeeping under its own key. */
    private static final int LEADER_NOTICE = 0;

    private static boolean worthRepeating(Seen seen, int notice, long now) {
        Long last = seen.toldAt.get(notice);
        if (last != null && now - last < TIER_NOTICE_MILLIS) return false;
        seen.toldAt.put(notice, now);
        return true;
    }

    /** A new top bounty is announced to the monsters waiting in the camp, with the raid horn. */
    private static void tellCamp(MinecraftServer server, RoundSnapshot round, Binding binding,
                                 Map<UUID, Bounty.Standing> standings, long now) {
        var leaders = new HashSet<UUID>();
        standings.forEach((id, standing) -> { if (standing.leader()) leaders.add(id); });
        var previous = binding.leaders;
        binding.leaders = leaders;
        if (previous == null) return;
        for (UUID leader : leaders) {
            if (previous.contains(leader)) continue;
            Long last = binding.leaderToldAt.get(leader);
            if (last != null && now - last < LEADER_NOTICE_MILLIS) continue;
            binding.leaderToldAt.put(leader, now);
            String name = round.participants().get(leader).name();
            for (var monster : server.getPlayerList().getPlayers()) {
                var identity = round.participants().get(monster.getUUID());
                if (identity == null || identity.role() != ParticipantRole.MONSTER_LOBBY || !identity.online()) continue;
                Notices.hint(monster, Notices.key(name) + " 成为头号悬赏");
                monster.connection.send(new ClientboundSoundPacket(SoundEvents.RAID_HORN, SoundSource.NEUTRAL,
                        monster.getX(), monster.getY(), monster.getZ(), .6f, 1, monster.getRandom().nextLong()));
            }
        }
    }

    /** The TAB footer line of a human: its own stars only. Empty for anyone else. */
    public static Optional<String> tabLine(ServerPlayer player, RoundSnapshot round) {
        var participant = round.participants().get(player.getUUID());
        if (participant == null || participant.role() != ParticipantRole.HUMAN_ACTIVE) return Optional.empty();
        var standing = Bounty.standing(round.rules(), round.participants(), player.getUUID());
        boolean locked = participant.threat().forLife(participant.lifeSequence()).locked();
        return Optional.of("你的悬赏 " + Bounty.starText(standing.stars()) + (locked ? "（管理员锁定）" : "")
                + (standing.leader() ? " · 头号悬赏" : ""));
    }
}
