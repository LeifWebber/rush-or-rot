package dev.rushorrot.celebration;

import dev.rushorrot.core.record.RecordBreak;
import dev.rushorrot.core.round.*;
import dev.rushorrot.notice.ClientEffects;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Main-thread, in-memory ceremony around the single winner. Everyone online is gathered at the dragon pool as a
 * plain survival player; nothing during it is recorded. A restart rotates instead of resuming it.
 */
public final class CelebrationRuntime {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("ror-celebration");
    private static final Map<MinecraftServer, CelebrationRuntime> SERVICES = new IdentityHashMap<>();
    /** Lets the native death animation play before the server replaces the body with a spectator. */
    private static final int SPECTATOR_RESPAWN_DELAY_TICKS = 20;
    /** The record beat follows each player's own result title after this long. */
    public static final int RECORD_BEAT_TICKS = 60;
    /** A refused or failed read of the round's record break is tried again after this long. */
    private static final int RECORD_RETRY_TICKS = 40;
    /** How far in front of a player the record's bolt strikes while the exit portal's chunk is not loaded. */
    private static final double FALLBACK_STRIKE_BLOCKS = 8;
    private final MinecraftServer server;
    private final RoundSession session;
    private final PlayerProfiles profiles;
    private final Supplier<RoundWorldBundle> worlds;
    private final Map<UUID, ServerPlayer> gathered = new HashMap<>();
    private final Set<UUID> fallen = new HashSet<>();
    private final Map<UUID, Integer> deathTicks = new HashMap<>();
    /** The round's result title, held until the gathered body has loaded the End so the move cannot clear it. */
    private final Map<UUID, String[]> titles = new HashMap<>();
    /** Reserve arrows spent in the celebration: kept in memory, never in the settled round. */
    private final Map<UUID, dev.rushorrot.core.round.Sortie.Reserve> arrowReserves = new HashMap<>();
    /** The server tick each player's result title was shown; the record beat follows {@link #RECORD_BEAT_TICKS} later. */
    private final Map<UUID, Integer> titledAt = new HashMap<>();
    /** Players whose record beat has played (or who have none to see). */
    private final Set<UUID> beaten = new HashSet<>();
    /** What this round's clear did to the records; null until the read lands. */
    private RecordBreak recordBreak;
    private boolean recordReading;
    private int recordRetryAt;
    /** Bumped whenever the record break must be read afresh, so an answer to an earlier read is ignored. */
    private long recordAsk;
    /** Above the exit portal's bedrock pillar, where the record's lightning strikes; found on first use. */
    private Vec3 strikeAt;
    private UUID roundId;
    private UUID winner;
    private String winnerName;
    private boolean awarded;
    private String endReason;
    private List<Slot> slots;
    private int nextSlot;
    private boolean stopping;

    private record Slot(Vec3 position, float yaw) {}

    private CelebrationRuntime(MinecraftServer server, RoundSession session, PlayerProfiles profiles,
            Supplier<RoundWorldBundle> worlds) {
        this.server = server; this.session = session; this.profiles = profiles; this.worlds = worlds;
    }

    public static void configure(MinecraftServer server, RoundSession session, PlayerProfiles profiles,
            Supplier<RoundWorldBundle> worlds) {
        SERVICES.put(server, new CelebrationRuntime(server, session, profiles, worlds));
    }
    public static void unconfigure(MinecraftServer server) { SERVICES.remove(server); }
    /**
     * The records changed while a round may be celebrating (an administrator voided or corrected it): the record beats
     * still to come follow the records as they now stand, so a voided round's beat never plays. Beats already shown stay.
     */
    public static void recordsChanged(MinecraftServer server) {
        var service = SERVICES.get(server);
        if (service == null || service.roundId == null) return;
        service.recordBreak = null; service.recordReading = false; service.recordRetryAt = 0; service.recordAsk++;
        service.readRecordBreak();
    }
    public static void nextRound(MinecraftServer server) {
        var service = SERVICES.get(server);
        if (service != null) service.reset(null);
    }
    /**
     * The dragon has fallen and the round is in its celebration or the rotation after it. Timing doubt (a recovered
     * round, an adjusted rescue) does not take the ceremony away: it only keeps the clear off the leaderboard, which the
     * records judge on their own ({@link RecordBreak#judge}). Without the ceremony a completed round had no way back to
     * camp until its result display ran out, and the dragon pool led into the round's overworld instead.
     */
    public static boolean successful(RoundSnapshot round) {
        return round.result() != null && round.result().kind() == RoundResult.Kind.COMPLETED
                && (round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING || round.phase() == RoundPhase.ROTATING);
    }

    public static void start(MinecraftServer server, RoundSnapshot round) {
        var service = SERVICES.get(server);
        if (service != null && successful(round)) service.track(round);
    }

    private void track(RoundSnapshot round) {
        if (round.roundId().equals(roundId)) return;
        reset(round);
    }

    private void reset(RoundSnapshot round) {
        gathered.clear(); fallen.clear(); deathTicks.clear(); arrowReserves.clear(); titles.clear();
        titledAt.clear(); beaten.clear(); recordBreak = null; recordReading = false; recordRetryAt = 0; recordAsk++; strikeAt = null;
        roundId = round == null ? null : round.roundId();
        winner = round == null ? null : round.result().winner();
        var participant = winner == null ? null : round.participants().get(winner);
        winnerName = participant == null ? "胜者" : dev.rushorrot.core.book.SafeBookText.literal(participant.name(), 64);
        awarded = false; endReason = null; slots = null; nextSlot = 0;
        // The round has settled into the records in the commit that started this celebration.
        if (round != null) readRecordBreak();
    }

    /** Returns true once the winner has left the celebration (pool, death or disconnect); the caller then rotates. */
    public static boolean tick(MinecraftServer server, RoundSnapshot round) {
        var service = SERVICES.get(server);
        return service != null && successful(round) && service.tick(round);
    }

    private boolean tick(RoundSnapshot round) {
        track(round);
        if (stopping || round.phase() == RoundPhase.ROTATING) return false;
        if (endReason != null) return true;
        if (winner == null) { requestEnd("胜者待核验"); return true; }
        if (server.getPlayerList().getPlayer(winner) == null) { requestEnd("胜者离线"); return true; }
        var bundle = worlds.get();
        if (bundle == null || !bundle.ready() || !LobbyWorld.open(server).ready()) return false;
        var end = bundle.level(Level.END);
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            try { gather(round, end, player); }
            catch (RuntimeException failure) { session.adapterFailure("庆祝集结失败", failure); return false; }
            if (endReason != null) return true;
        }
        titles.entrySet().removeIf(entry -> {
            var body = gathered.get(entry.getKey());
            if (body == null || server.getPlayerList().getPlayer(entry.getKey()) != body) return true;
            if (body.level() != end || body.connection == null || !body.connection.hasClientLoaded()) return false;
            Notices.title(body, entry.getValue()[0], entry.getValue()[1]);
            titledAt.putIfAbsent(entry.getKey(), server.getTickCount());
            return true;
        });
        recordBeats(end);
        return false;
    }

    /**
     * The record beat (issue #131), a few seconds after each player's own result title: when the clear beat the server's
     * fastest, everyone sees a harmless bolt strike the exit portal and the record's title; when it only beat the
     * winner's own best, the winner alone reads it and hears the level-up chime. The read of the round's record break
     * starts with the celebration; a beat whose moment comes before it lands waits for it, and one still waiting when
     * the celebration ends never plays.
     */
    private void recordBeats(ServerLevel end) {
        if (recordBreak == null) { readRecordBreak(); return; }
        int now = server.getTickCount();
        for (var entry : titledAt.entrySet()) {
            var id = entry.getKey();
            if (beaten.contains(id) || now - entry.getValue() < RECORD_BEAT_TICKS) continue;
            var body = gathered.get(id);
            if (body == null || server.getPlayerList().getPlayer(id) != body) continue;
            if (body.level() != end || body.connection == null || !body.connection.hasClientLoaded()) continue;
            beaten.add(id);
            beat(body, id.equals(winner), end);
        }
    }

    private void beat(ServerPlayer body, boolean isWinner, ServerLevel end) {
        var result = recordBreak;
        switch (result.kind()) {
            case FIRST_RECORD, NEW_RECORD -> {
                ClientEffects.lightning(body, strikeAt(end, body));
                Notices.title(body, result.title(), result.subtitle());
            }
            case PERSONAL_BEST -> {
                if (!isWinner) return;
                // An empty title still shows its subtitle: the native client draws both while the title is set.
                Notices.title(body, "", result.subtitle());
                ClientEffects.sound(body, SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1f, 1f);
            }
            case NONE -> {}
        }
    }

    /**
     * Top of the exit portal's bedrock pillar, where the dragon egg sits. The pillar's chunk is never loaded for this:
     * while it is not loaded, the bolt strikes {@link #FALLBACK_STRIKE_BLOCKS} in front of {@code observer} instead.
     */
    private Vec3 strikeAt(ServerLevel end, ServerPlayer observer) {
        if (strikeAt == null) {
            if (end.getChunkSource().getChunkNow(0, 0) == null)
                return observer.position().add(Vec3.directionFromRotation(0, observer.getYRot()).scale(FALLBACK_STRIKE_BLOCKS));
            var pillar = end.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, BlockPos.ZERO);
            strikeAt = Vec3.atBottomCenterOf(pillar);
        }
        return strikeAt;
    }

    private void readRecordBreak() {
        if (recordReading || roundId == null || server.getTickCount() < recordRetryAt) return;
        recordReading = true;
        var asked = roundId; long ask = recordAsk;
        CompletionStage<RecordBreak> pending;
        try { pending = session.records().recordBreak(asked); }
        catch (RuntimeException error) { pending = CompletableFuture.failedFuture(error); }
        pending.whenComplete((value, error) -> {
            Runnable answer = () -> {
                if (!asked.equals(roundId) || ask != recordAsk) return;
                recordReading = false;
                if (error != null || value == null) {
                    LOGGER.debug("The celebration could not read round {}'s record break yet", asked, error);
                    recordRetryAt = server.getTickCount() + RECORD_RETRY_TICKS;
                    return;
                }
                recordBreak = value;
                LOGGER.info("Round {} record break: {}", asked, value.kind());
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }

    private void gather(RoundSnapshot round, ServerLevel end, ServerPlayer player) {
        var id = player.getUUID();
        if (profiles.failure(id).isPresent() || !profiles.isReady(id, round)) return;
        // Whoever is building in a workshop draft stays there; they are gathered once they come back to camp.
        if (profiles.buildingLevel(player).isPresent()) return;
        boolean isWinner = id.equals(winner);
        if (gathered.get(id) == player) {
            if (!player.isDeadOrDying()) return;
            if (isWinner) { requestEnd("胜者阵亡"); return; }
            fallen.add(id);
            int diedAt = deathTicks.computeIfAbsent(id, ignored -> server.getTickCount());
            if (server.getTickCount() - diedAt < SPECTATOR_RESPAWN_DELAY_TICKS) return;
            deathTicks.remove(id);
            // Vanilla void damage also reaches spectators, so a body lost below the island returns to the ring.
            var slot = player.level() == end && player.getY() >= end.getMinY()
                    ? new Slot(player.position(), player.getYRot()) : slot(end);
            gathered.put(id, profiles.respawnInCelebration(player, round, end, slot.position(), slot.yaw(), GameType.SPECTATOR));
            LOGGER.info("Fallen {} now spectates the celebration", id);
            return;
        }
        ServerPlayer body;
        if (isWinner) {
            if (player.isDeadOrDying()) body = respawn(round, end, player, GameType.SURVIVAL);
            else if (profiles.realRoundBody(player)) {
                if (player.level() != end) move(end, player);
                body = player;
            } else body = guest(round, end, player, GameType.SURVIVAL);
            if (!awarded) { CelebrationKit.award(body); awarded = true; }
            titles.putIfAbsent(id, new String[] {"你获胜了", "奖励你鞘翅和烟花，尽情庆祝吧"});
        } else if (fallen.contains(id)) {
            body = guest(round, end, player, GameType.SPECTATOR);
            titles.putIfAbsent(id, new String[] {winnerName + " 击败了末影龙", "下一次再努力吧"});
        } else if (profiles.realRoundBody(player)) {
            move(end, player);
            body = player;
            titles.putIfAbsent(id, new String[] {winnerName + " 最终击败了末影龙", "下一次再努力吧"});
        } else {
            body = guest(round, end, player, GameType.SURVIVAL);
            titles.putIfAbsent(id, new String[] {winnerName + " 击败了末影龙", "下一次再努力吧"});
        }
        gathered.put(id, body);
        LOGGER.info("Gathered {} for winner {}: {} in {}", id, winner, body.gameMode.getGameModeForPlayer(), body.level().dimension().identifier());
    }

    private void move(ServerLevel end, ServerPlayer player) {
        var slot = slot(end);
        profiles.moveIntoCelebration(player, end, slot.position(), slot.yaw());
    }

    private ServerPlayer guest(RoundSnapshot round, ServerLevel end, ServerPlayer player, GameType mode) {
        var slot = slot(end);
        return profiles.enterCelebrationAsGuest(player, round, end, slot.position(), slot.yaw(), mode);
    }

    private ServerPlayer respawn(RoundSnapshot round, ServerLevel end, ServerPlayer player, GameType mode) {
        var slot = slot(end);
        return profiles.respawnInCelebration(player, round, end, slot.position(), slot.yaw(), mode);
    }

    private Slot slot(ServerLevel end) {
        if (slots == null) slots = ring(end);
        return slots.get(nextSlot++ % slots.size());
    }

    /** Safe island surface around the exit portal, every slot facing the dragon pool. */
    private static List<Slot> ring(ServerLevel end) {
        var result = new ArrayList<Slot>();
        for (int radius : new int[] {8, 11}) for (int i = 0; i < 16; i++) {
            double angle = Math.PI * 2 * i / 16;
            int x = (int) Math.round(Math.cos(angle) * radius), z = (int) Math.round(Math.sin(angle) * radius);
            end.getChunk(x >> 4, z >> 4);
            var feet = new BlockPos(x, end.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            if (!RoundWorldBundle.safeStanding(end, feet)) continue;
            var position = Vec3.atBottomCenterOf(feet);
            result.add(new Slot(position, (float) Math.toDegrees(Math.atan2(position.x - 0.5, 0.5 - position.z))));
        }
        // The round bundle keeps the native obsidian platform safe even if the island surface was dug away.
        if (result.isEmpty()) result.add(new Slot(Vec3.atBottomCenterOf(ServerLevel.END_SPAWN_POINT), 0));
        return List.copyOf(result);
    }

    private void requestEnd(String reason) {
        if (endReason != null) return;
        endReason = reason;
        LOGGER.info("Celebration of round {} ends: {}", roundId, reason);
        // Everybody is simply brought back to camp; the end of the celebration needs no announcement.
    }

    /** The End during a successful celebration: native survival rules, with combat attribution still sealed. */
    public static boolean arena(ServerLevel level) {
        var service = SERVICES.get(level.getServer());
        if (service == null || service.stopping || service.session.state() != RoundSession.State.OPEN) return false;
        var round = service.session.snapshot().orElse(null);
        var bundle = service.worlds.get();
        return round != null && successful(round) && round.phase() != RoundPhase.ROTATING
                && round.roundId().equals(service.roundId) && bundle != null && bundle.ready() && level == bundle.level(Level.END);
    }

    /**
     * The winner's rockets carry a blast (CelebrationKit), and a native rocket boosting a glider deals that blast to
     * its rider in full: a few boosts would kill the winner and end the party. Celebration fireworks hurt nobody.
     */
    public static boolean harmlessFirework(ServerLevel level, net.minecraft.world.damagesource.DamageSource source) {
        return source.is(net.minecraft.world.damagesource.DamageTypes.FIREWORKS) && arena(level);
    }

    public static boolean arena(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        return service != null && service.gathered.get(player.getUUID()) == player && arena(player.level());
    }

    /** Gathering and celebrating must not award native advancements; the round's progress record is already closed. */
    public static boolean sealsProgress(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        var round = service == null ? null : service.session.snapshot().orElse(null);
        return round != null && successful(round);
    }

    public static boolean winner(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        return service != null && player.getUUID().equals(service.winner) && arena(player);
    }

    public static void died(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        if (service == null || service.gathered.get(player.getUUID()) != player) return;
        if (player.getUUID().equals(service.winner)) service.requestEnd("胜者阵亡");
        else {
            service.fallen.add(player.getUUID());
            service.deathTicks.put(player.getUUID(), service.server.getTickCount());
        }
    }

    public static void disconnected(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        if (service == null || service.gathered.get(player.getUUID()) != player) return;
        service.gathered.remove(player.getUUID());
        var round = service.session.snapshot().orElse(null);
        if (player.getUUID().equals(service.winner) && round != null && successful(round) && round.phase() != RoundPhase.ROTATING) {
            service.requestEnd("胜者离线");
        }
    }

    /** Called by native end portal routing. The pool never moves anyone; only the winner's entry ends the ceremony. */
    public static boolean enterExitPortal(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        var round = service == null ? null : service.session.snapshot().orElse(null);
        var bundle = service == null ? null : service.worlds.get();
        if (round == null || !successful(round) || bundle == null || !bundle.ready() || player.level() != bundle.level(Level.END)) return false;
        if (player.getUUID().equals(service.winner) && service.gathered.get(player.getUUID()) == player
                && round.phase() != RoundPhase.ROTATING) service.requestEnd("胜者跳入龙池");
        return true;
    }

    /** A celebration death is replaced by the server; the client's own respawn request must not race it. */
    public static boolean ownsRespawn(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        var round = service == null ? null : service.session.snapshot().orElse(null);
        return round != null && successful(round)
                && (service.gathered.get(player.getUUID()) == player || RoundWorldBundle.owns(player.level()));
    }

    /** Returns true only after every connected body is back in the lobby and its profile work has completed. */
    public static boolean evacuate(MinecraftServer server, RoundSnapshot round) {
        var service = SERVICES.get(server);
        return service == null || !successful(round) || service.evacuate(round);
    }

    private boolean evacuate(RoundSnapshot round) {
        if (stopping || !LobbyWorld.open(server).ready()) return false;
        boolean returned = true;
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            var id = player.getUUID();
            if (profiles.failure(id).isPresent()) continue;
            // A builder was never gathered and has no body of this round: its draft goes on into the next one.
            if (PlayerProfiles.building(player)) continue;
            if (!profiles.isReady(id, round)) { returned = false; continue; }
            if (gathered.get(id) == player || RoundWorldBundle.owns(player.level()) || player.isDeadOrDying()) {
                try { player = profiles.finishCelebration(player, round); }
                catch (RuntimeException failure) { session.adapterFailure("庆祝撤离失败", failure); return false; }
                gathered.remove(id);
            }
            if (!profiles.isReady(id, round) || !LobbyWorld.isLobby(player.level())) returned = false;
        }
        return returned;
    }

    /**
     * A gathered skeleton's reserve arrows (docs/plan/骷髅专武.md §8), kept in memory from the first reading on: what the
     * settled round left it ({@link RoundSession#arrowReserve}, the events still queued for it counted), moved at that
     * moment onto its quarry's stars in the settled round, which is frozen ({@link #takeOver}); then whatever it spends
     * in the celebration. Empty for a body that stocks none.
     */
    public static java.util.Optional<dev.rushorrot.core.round.Sortie.Reserve> arrowReserve(ServerPlayer player) {
        var service = SERVICES.get(player.level().getServer());
        return service == null ? java.util.Optional.empty() : service.reserve(player, System.currentTimeMillis());
    }

    /** One reserve arrow spent at {@code now} in the celebration; false with none to hand. */
    public static boolean spendArrow(ServerPlayer player, long now) {
        var service = SERVICES.get(player.level().getServer());
        var reserve = service == null ? null : service.reserve(player, now).orElse(null);
        if (reserve == null || reserve.at(now).arrows() == 0) return false;
        service.arrowReserves.put(player.getUUID(), reserve.spend(now));
        return true;
    }

    private java.util.Optional<dev.rushorrot.core.round.Sortie.Reserve> reserve(ServerPlayer player, long now) {
        var local = arrowReserves.get(player.getUUID());
        if (local != null) return java.util.Optional.of(local);
        var taken = takeOver(session, player.getUUID(), now);
        taken.ifPresent(reserve -> arrowReserves.put(player.getUUID(), reserve));
        return taken;
    }

    /**
     * The stock the celebration takes over from {@code session} at {@code now}: the settled round's, its queued events
     * counted, moved onto the quarry's stars in that round. Taken once and kept, so the move has one moment and the
     * stock fills on the frozen table from then on.
     */
    public static java.util.Optional<dev.rushorrot.core.round.Sortie.Reserve> takeOver(RoundSession session, UUID playerId, long now) {
        var round = session.snapshot().orElse(null);
        if (round == null) return java.util.Optional.empty();
        int stars = dev.rushorrot.core.round.HuntPressure.quarryStars(round, playerId);
        return session.arrowReserve(playerId).map(reserve -> reserve.restar(stars, now));
    }

    public static void prepareStop(MinecraftServer server) {
        var service = SERVICES.get(server);
        // The ordinary stop path returns every body to the lobby; a restart rotates rather than resuming.
        if (service != null) service.stopping = true;
    }
}
