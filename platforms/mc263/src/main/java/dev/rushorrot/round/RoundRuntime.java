package dev.rushorrot.round;

import dev.rushorrot.RushOrRotProperties;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.api.ReplayPort;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.world.RoundWorldBundle;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.celebration.CelebrationRuntime;
import dev.rushorrot.world.ClosedWorlds;
import dev.rushorrot.world.RoundWorldPaths;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.record.ProgressRuntime;
import dev.rushorrot.record.TabListRuntime;
import dev.rushorrot.record.HistoryCommands;
import dev.rushorrot.admin.AdminCommands;
import dev.rushorrot.core.book.HistoryBookService;
import dev.rushorrot.core.record.*;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.book.BookInventorySaver;
import dev.rushorrot.book.BookReader;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.persistence.EvidenceWrite;
import net.minecraft.world.level.Level;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Explicitly enabled formal round adapter; competition state stays separate from development tooling. */
public final class RoundRuntime {
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-round");
    private static final Map<MinecraftServer, RoundSession> SESSIONS = new IdentityHashMap<>();
    /** What this start-up's triage of the competition data (CompetitionDataTriage) tells each operator who joins. */
    private static final Map<MinecraftServer, String> DISCARD_NOTES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, RoundWorldBundle> WORLDS = new IdentityHashMap<>();
    private static final Map<MinecraftServer, PlayerProfiles> PROFILES = new IdentityHashMap<>();
    /** Human bodies whose death loot was just sealed for their next life; their death leaves no 遗落之地 behind. */
    private static final java.util.Set<ServerPlayer> KEPT = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

    /**
     * {@code dropAllDeathLoot}, before vanilla spills anything: a human of this round whose death pays its totem to a
     * monster player (the same {@link dev.rushorrot.core.round.TotemDrop#release} the engine applies on commit) keeps
     * its belongings and experience for its next human life (docs/plan/悬赏分档与追猎强度.md §1). Any other death drops
     * as vanilla does.
     */
    public static void keepBelongingsAtDeath(ServerPlayer player, net.minecraft.world.damagesource.DamageSource source) {
        var server = player.level().getServer();
        var session = SESSIONS.get(server);
        var profiles = PROFILES.get(server);
        var round = session == null ? null : session.snapshot().orElse(null);
        if (round == null || profiles == null
                || CelebrationRuntime.successful(round) || !RoundWorldBundle.owns(player.level())) return;
        var participant = round.participants().get(player.getUUID());
        if (participant == null || participant.role() != ParticipantRole.HUMAN_ACTIVE) return;
        var credit = CombatRuntime.peekKillCredit(player.level(), player, source);
        if (!(dev.rushorrot.core.round.TotemDrop.release(round, player.getUUID(), credit).orElse(null)
                instanceof dev.rushorrot.core.round.TotemDrop.Release.ToMonster)) return;
        if (profiles.keepBelongings(player, round.roundId(), participant.lifeSequence())) KEPT.add(player);
    }

    /** What camp tells the dead human, judged by the same {@code release} that decided its head. */
    private static final Map<MinecraftServer, Map<java.util.UUID, String>> ADMITTED = new IdentityHashMap<>();
    /** Player → round whose life began after the challenge started. In memory; after a restart, challenge time decides. */
    private static final Map<MinecraftServer, Map<java.util.UUID, java.util.UUID>> LATE_ENTRANTS = new IdentityHashMap<>();
    private static final Map<MinecraftServer, CompletableFuture<Void>> RELEASES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, ReplayPort> RECORDINGS = new IdentityHashMap<>();
    private static final Map<MinecraftServer, CompletableFuture<Void>> REPLAY_FLUSHES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, dev.rushorrot.record.TabRecord> TAB_RECORDS = new IdentityHashMap<>();
    private static final Map<MinecraftServer, HistoryBookService> BOOKS = new IdentityHashMap<>();
    private static final Map<MinecraftServer, Map<UUID, BookAttempt>> BOOK_ATTEMPTS = new IdentityHashMap<>();
    private static boolean initialized;
    private static final AdminCommands ADMIN = new AdminCommands(SESSIONS::get,
            server -> Optional.ofNullable(WORLDS.get(server)).flatMap(RoundWorldBundle::failure),
            (server, expectedFailure) -> {
                var worlds = WORLDS.get(server);
                if (worlds == null || !worlds.failure().filter(expectedFailure::equals).isPresent()) {
                    throw new IllegalStateException("世界准备目标已改变，请重新核对。");
                }
                worlds.retry();
            });

    private RoundRuntime() {}

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        dev.rushorrot.participation.ParticipationControl.registerCommands();
        dev.rushorrot.lobby.workshop.Workshop.registerCommands();
        dev.rushorrot.permission.WorkshopRosters.initialize();
        dev.rushorrot.permission.WorkshopRosterCommands.register();
        dev.rushorrot.world.RoundWorldRouting.registerFormalOverworld(RoundRuntime::formalOverworld);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (!RushOrRotProperties.competitionEnabled()) return;
            // Before anything opens the round database, its profiles or checkpoints: data this build cannot carry on
            // would stop the competition, so what it cannot (the round in play, or all of it) moves aside, and a rules
            // change gives up the round in play and may open a season (CompetitionDataTriage).
            var triaged = triage(server, dev.rushorrot.storage.CompetitionDataTriage.Pass.BEFORE_RESTORE);
            var recovery = dev.rushorrot.storage.FullCheckpoint.Recovery.none();
            // A triage that failed keeps the competition closed for this start, the database unopened: the next start
            // takes everything up again from the top, the restore included, so it is not run on data half set aside.
            if (triaged.blocked().isEmpty()) {
                recovery = new dev.rushorrot.storage.FullCheckpoint(server.getWorldPath(LevelResource.ROOT)).restore();
                if (!recovery.message().isEmpty()) LOGGER.warn("{}", recovery.message());
                // The restore has had its chance to repair the database; whatever still cannot be read goes the same way,
                // a live reset that waited for the restore is made, and records the session is about to migrate are
                // backed up first.
                triaged = triage(server, dev.rushorrot.storage.CompetitionDataTriage.Pass.AFTER_RESTORE);
                if (triaged.roundGivenUp()) recovery = dev.rushorrot.storage.FullCheckpoint.Recovery.none();
            }
            var lobby = LobbyWorld.open(server);
            var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT).resolve("rush_or_rot/profiles"),
                    lobby::holdingLevel, () -> lobby.ready() ? lobby.landingSpot(dev.rushorrot.core.lobby.plan.Landing.CENTRAL).position() : lobby.holdingSpawn());
            PlayerProfiles.install(server, profiles);
            PROFILES.put(server, profiles);
            dev.rushorrot.permission.WorkshopRosters.configure(server);
            dev.rushorrot.lobby.workshop.Workshop.configure(server, profiles);
            ADMITTED.put(server, new java.util.HashMap<>());
            LATE_ENTRANTS.put(server, new java.util.HashMap<>());
            ServerDifficulty.applyFirstRunDefault(server);
            var reference = new RoundSession[1];
            var bootstrapCallbacks = new ArrayDeque<Runnable>();
            var session = new RoundSession(server.getWorldPath(LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE),
                    MonotonicClock.system(), task -> MainThreadExecutor.forServer(server).execute(() -> {
                        // The queue never enters vanilla's non-thread-safe reentrant executor on IO.
                        // close() drains durable futures; the owner thread may apply bootstrap inline if
                        // bootstrap IO finished before constructor return.
                        if (reference[0] == null) bootstrapCallbacks.add(task);
                        else if (SESSIONS.get(server) == reference[0]) task.run();
                    }), (message, error) -> LOGGER.error(message, error), recovery.restored(), recovery.message(),
                    () -> ServerDifficulty.current(server), dev.rushorrot.ModVersion.current(),
                    dev.rushorrot.RulesVersion.version(), triaged.blocked().orElse(""));
            reference[0] = session;
            SESSIONS.put(server, session);
            new dev.rushorrot.storage.RecoveryRuntime(server, session, profiles,
                    () -> WORLDS.get(server), bundle -> {
                        if (bundle == null) WORLDS.remove(server); else WORLDS.put(server, bundle);
                    }, () -> RECORDINGS.get(server), () -> {
                        ADMITTED.get(server).clear(); RELEASES.remove(server); REPLAY_FLUSHES.remove(server);
                        BOOK_ATTEMPTS.get(server).clear();
                        dev.rushorrot.storage.FullCheckpointRuntime.close(server);
                    });
            dev.rushorrot.participation.ParticipationControl.configure(server, session, profiles);
            dev.rushorrot.observe.Observation.configure(server, session, profiles);
            LobbyRuntime.configure(server, session, profiles, () -> WORLDS.get(server));
            dev.rushorrot.lobby.HumanEntry.configure(server, session, profiles, () -> WORLDS.get(server));
            CelebrationRuntime.configure(server, session, profiles, () -> WORLDS.get(server));
            dev.rushorrot.pact.DuskPactRuntime.configure(server, new dev.rushorrot.pact.DuskPactRuntime.Access() {
                public Optional<RoundSnapshot> snapshot() { return session.snapshot(); }
                public net.minecraft.server.level.ServerLevel overworld() { return formalOverworld(server); }
                public dev.rushorrot.pact.DuskPactData data() { return WORLDS.get(server).duskPact(); }
                public boolean formalLevel(net.minecraft.server.level.ServerLevel level) {
                    var overworld = overworld();
                    return overworld != null && RoundWorldBundle.sameRound(overworld, level);
                }
                // Periodic checkpoints commit through applyPlayers while the world save blocks the server thread;
                // hiding there would leave the bar off the client until the save finishes.
                public boolean locked() { return session.competitionLocked() && !session.savingFullCheckpoint(); }
            });
            dev.rushorrot.death.DeathNarration.configure(server, session::snapshot);
            // Formal round worlds use ordinary survival rules, including their spawn; only the camp is sealed.
            ProtectionRuntime.configure(server, level -> session.snapshot().isPresent()
                    && (LobbyWorld.isLobby(level) || level == server.overworld()));
            TabListRuntime.configure(server);
            TAB_RECORDS.put(server, new dev.rushorrot.record.TabRecord(server, () -> session.records().leaderboard(1, 0).thenApply(board -> board.isEmpty()
                    ? java.util.OptionalLong.empty() : java.util.OptionalLong.of(board.getFirst().round().challengeMillis()))));
            dev.rushorrot.lobby.CampCrowning.configure(server, new dev.rushorrot.lobby.CampCrowning.Ledger() {
                @Override public java.util.concurrent.CompletionStage<Boolean> played(UUID round, UUID player) { return session.records().crownCeremonyPlayed(round, player); }
                @Override public java.util.concurrent.CompletionStage<?> record(UUID round, UUID player) { return session.records().recordCrownCeremony(round, player); }
            });
            BOOK_ATTEMPTS.put(server, new java.util.HashMap<>());
            BOOKS.put(server, new HistoryBookService(new HistoryBookService.HistorySource() {
                @Override public java.util.concurrent.CompletionStage<Optional<RoundHistory>> latestHistoryBefore(long sequence) { return session.records().latestHistoryBefore(sequence); }
                @Override public java.util.concurrent.CompletionStage<Optional<dev.rushorrot.core.book.ReportFacts>> report(UUID roundId, UUID reader) {
                    return session.records().report(roundId, reader);
                }
            }, new HistoryBookService.Claims() {
                @Override public java.util.concurrent.CompletionStage<Optional<BookClaim>> ensureAutomaticBookClaim(UUID playerId, UUID roundId, int edition) { return session.ensureBook(playerId, roundId, edition); }
                @Override public java.util.concurrent.CompletionStage<Boolean> markBookDelivered(BookClaim claim) { return session.markBookDelivered(claim.playerId(), claim.roundId(), claim.edition()); }
            }, new WrittenBookPort(server, (tag, playerId) -> {
                var player = server.getPlayerList().getPlayer(playerId);
                return player != null && session.snapshot().filter(round -> round.roundId().equals(tag.roundId())).isPresent()
                        && canReceiveBook(player);
            }, new BookInventorySaver(server)), MonotonicClock.system()));
            session.onCommitted((before, after) -> applyPlayers(server, session.committedEventType(), before, after));
            session.totemAttendance(round -> dev.rushorrot.revival.TotemDrops.attended(server, round));
            // 末地传送门公布: entries through the overworld's End portals, the End's occupants and the portals' bowties.
            var endPortals = new dev.rushorrot.endportal.EndPortalEntries.Access() {
                @Override public Optional<RoundSnapshot> view() { return session.view(); }
                @Override public boolean overworld(net.minecraft.server.level.ServerLevel level) { return level != null && formalLevel(server, Level.OVERWORLD) == level; }
                @Override public boolean end(net.minecraft.server.level.ServerLevel level) { return level != null && formalLevel(server, Level.END) == level; }
                @Override public boolean report(net.minecraft.server.level.ServerPlayer player, dev.rushorrot.core.round.EndPortalPlace place) {
                    var round = session.snapshot().orElse(null);
                    var participant = round == null ? null : round.participants().get(player.getUUID());
                    return participant == null || session.endPortalEntered(round.roundId(), participant.id(), participant.lifeSequence(), place);
                }
            };
            dev.rushorrot.endportal.EndPortalEntries.configure(server, endPortals);
            dev.rushorrot.locator.EndPortalWaypoints.configure(server, endPortals);
            session.endPresence(round -> dev.rushorrot.endportal.EndPortalEntries.inEnd(server, round));
            // 下界要塞的发现与公布: the revealed fortresses' bowties in the round's nether.
            var fortressMarkers = new dev.rushorrot.locator.FortressWaypoints.Access() {
                @Override public Optional<RoundSnapshot> view() { return session.view(); }
                @Override public boolean nether(net.minecraft.server.level.ServerLevel level) { return level != null && formalLevel(server, Level.NETHER) == level; }
            };
            dev.rushorrot.locator.FortressWaypoints.configure(server, fortressMarkers);
            // 命运图腾 in hand: the bowtie points at the nearest fortress still holding a blaze spawner, with its coordinates.
            dev.rushorrot.locator.FortressWaypoints.aim(server, dev.rushorrot.locator.TotemFortressGuide.configure(server, fortressMarkers,
                    dev.rushorrot.locator.TotemFortressGuide.Fortresses.LIVE,
                    player -> dev.rushorrot.lobby.LobbyInteractions.get(server).map(router -> router.hints(player))));
            // 下界要塞的有笼判定: every spawner removed from the round's nether, 命运图腾's search, and the spawners monsters spare.
            dev.rushorrot.fortress.FortressSpawners.configure(server, new dev.rushorrot.fortress.FortressSpawners.Access() {
                @Override public Optional<UUID> netherRound(net.minecraft.server.level.ServerLevel level) {
                    return dev.rushorrot.fortress.FortressSpawners.roundNether(level);
                }
                @Override public Optional<RoundSnapshot> snapshot() { return session.snapshot(); }
                @Override public boolean report(UUID roundId, dev.rushorrot.core.round.StructurePlace place) { return session.spawnerBroken(roundId, place); }
            });
            // The records' one listener: the TAB list, the camp's podium and honours and the automatic reports follow corrections.
            session.onRecordsChanged(() -> {
                refreshTab(server, true);
                dev.rushorrot.lobby.LobbyInteractions.recordsChanged(server);
                dev.rushorrot.celebration.CelebrationRuntime.recordsChanged(server);
                recheckBooks(server);
            });
            ProgressRuntime.configure(server, player -> {
                var round = session.view().orElse(null);
                var worlds = WORLDS.get(server);
                var participant = round == null ? null : round.participants().get(player.getUUID());
                if (round == null || round.phase() != RoundPhase.RUNNING || session.competitionLocked() || !player.isAlive() || participant == null || !participant.online()
                        || participant.role() != ParticipantRole.HUMAN_ACTIVE || worlds == null || !worlds.ready()
                        || !profiles.isReady(player.getUUID(), round)
                        || !RoundWorldBundle.sameRound(worlds.level(Level.OVERWORLD), player.level())) return Optional.empty();
                return Optional.of(new ProgressRuntime.Context(round.roundId(), round.challengeNanos()));
            }, session::recordProgress);
            dev.rushorrot.bounty.BountyRuntime.configure(server, session);
            CombatRuntime.configure(server, new CombatRuntime.RoundAccess() {
                @Override public Optional<java.util.UUID> roundOf(net.minecraft.server.level.ServerLevel level) {
                    var round = session.snapshot().orElse(null);
                    var worlds = WORLDS.get(server);
                    return round != null && worlds != null && worlds.ready()
                            && RoundWorldBundle.sameRound(worlds.level(Level.OVERWORLD), level)
                            ? Optional.of(round.roundId()) : Optional.empty();
                }
                @Override public Optional<CombatActor> actor(java.util.UUID roundId, java.util.UUID playerId) {
                    if (session.competitionLocked()) return Optional.empty();
                    return session.snapshot().filter(round -> round.roundId().equals(roundId))
                            .map(round -> round.participants().get(playerId))
                            .filter(participant -> participant.role() == ParticipantRole.HUMAN_ACTIVE)
                            .map(participant -> new CombatActor(participant.id(), participant.role(), participant.lifeSequence(), 0));
                }
                // The winner's celebration End plays by native survival rules; actor() stays empty, so nothing is attributed.
                @Override public boolean competitionFrozen(net.minecraft.server.level.ServerLevel level) {
                    return session.competitionLocked() && !CelebrationRuntime.arena(level);
                }
                @Override public boolean mayDamage(net.minecraft.server.level.ServerLevel level, UUID batchId) {
                    return !session.competitionLocked() || session.terminal().terminalBatchId().filter(id -> id.equals(batchId)).isPresent()
                            || CelebrationRuntime.arena(level);
                }
                @Override public void batchClosed(UUID roundId, UUID batchId) { session.terminal().finishDamageBatch(roundId, batchId); }
                @Override public void playerDamaged(net.minecraft.server.level.ServerLevel level, ServerPlayer victim,
                        dev.rushorrot.core.combat.CombatOrigin origin, float incomingDamage, boolean ownBowArrow) {
                    var round = session.snapshot().orElse(null);
                    var worlds = WORLDS.get(server);
                    var target = round == null ? null : round.participants().get(victim.getUUID());
                    if (target == null || target.role() != ParticipantRole.HUMAN_ACTIVE || worlds == null || !worlds.ready()) return;
                    dev.rushorrot.hunt.HuntBossBars.damaged(victim, origin, round);
                    session.damageCredit().recordMonsterDamage(origin.roundId(), origin.actor().playerId(), (int) origin.actor().lifeSequence(),
                            (int) origin.actor().deploymentSequence(), victim.getUUID(), Math.round((double) incomingDamage * 1000), ownBowArrow);
                }
            }, (event, blow) -> {
                var worlds = WORLDS.get(server);
                var dragon = verifiedFirstDragon(worlds, event);
                if (dragon.isPresent()) {
                    // Looked at now, while the blow lands; the session keeps it only if the arbiter names this attacker.
                    session.terminal().captureDragonDeath(event, dragon.orElseThrow(), dev.rushorrot.record.FinisherLooks.capture(server, event, blow));
                    return;
                }
                session.terminal().captureLethalEvidence(event);
                session.recordEvidence(new EvidenceWrite(event.roundId(), event.eventId(), "COMBAT", CombatEventCodec.encode(event)));
            });
            while (!bootstrapCallbacks.isEmpty()) bootstrapCallbacks.remove().run();
            LOGGER.info("Competition enabled; independent world preparation and player profile isolation gate participation");
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            var session = SESSIONS.get(server);
            if (session == null) return;
            try {
                var lobby = LobbyWorld.open(server);
                lobby.tick();
                dev.rushorrot.lobby.pack.LobbyAdmin.tick(server);
                dev.rushorrot.lobby.LobbyInteractions.tick(server);
                dev.rushorrot.lobby.HumanEntry.readOnlyTick(server);
                // Builders who may not stay go back before any profile, recovery or checkpoint step can read their bodies.
                // A workshop fault must not stop the round; the profile service still ends invalid builders itself.
                try { dev.rushorrot.lobby.workshop.Workshop.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Workshop update failed", error); }
                try { dev.rushorrot.lobby.CampTool.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Camp tools update failed", error); }
                // Before recovery may end the tick: honours are taken back from every body that left camp, paused or not.
                try { dev.rushorrot.lobby.CampHonours.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Camp honours update failed", error); }
                try { dev.rushorrot.lobby.CampCrowning.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Camp crowning failed", error); }
                dev.rushorrot.admin.AdminAlerts.tick(server, ADMIN.fault(server));
                try { dev.rushorrot.notice.SeasonNotices.tick(server, session); }
                catch (RuntimeException error) { LOGGER.error("Season notices failed", error); }
                if (dev.rushorrot.storage.RecoveryRuntime.tick(server)) return;
                if (lobby.failure().isPresent() && session.state() != RoundSession.State.FAILED
                        && session.state() != RoundSession.State.RECHECKING) {
                    throw new IllegalStateException(lobby.failure().orElseThrow());
                }
                if (session.state() == RoundSession.State.FAILED || session.state() == RoundSession.State.RECHECKING
                        || session.snapshot().filter(r -> r.phase() == RoundPhase.RECOVERY_REQUIRED).isPresent()) {
                    var round = session.snapshot().orElse(null);
                    if (round != null) for (var player : server.getPlayerList().getPlayers()) {
                        var profiles = PROFILES.get(server);
                        if (profiles.manages(player)) profiles.returnToLobby(player);
                    }
                    dev.rushorrot.lobby.HumanEntry.pause(server);
                    refreshTab(server, false);
                    return;
                }
                var round = session.snapshot().orElse(null);
                if (round == null) return;
                var worlds = WORLDS.get(server);
                if (worlds == null && !(round.phase() == RoundPhase.ROTATING && round.timingUncertain())) {
                    worlds = RoundWorldBundle.open(server, round);
                    WORLDS.put(server, worlds);
                }
                if (worlds != null) worlds.tick();
                var profiles = PROFILES.get(server);
                var activeWorlds = worlds;
                profiles.tick(round);
                dev.rushorrot.participation.ParticipationControl.reconcile(server);
                refreshTab(server, false);
                if (worlds != null && worlds.ready() && lobby.ready()) session.adaptersReady(round.roundId());
                if (round.phase() == RoundPhase.ROTATING) {
                    if (!CelebrationRuntime.evacuate(server, round)) { session.tick(); return; }
                    rotate(server, session, round, worlds, profiles);
                    session.tick();
                    return;
                }
                if (CelebrationRuntime.successful(round)) {
                    if (CelebrationRuntime.tick(server, round)) session.celebrationComplete(round.roundId());
                    LobbyRuntime.tick(server);
                    session.tick();
                    return;
                }
                dev.rushorrot.lobby.HumanEntry.tick(server);
                for (var player : java.util.List.copyOf(server.getPlayerList().getPlayers())) {
                    var profileFailure = profiles.failure(player.getUUID());
                    if (profileFailure.isPresent()) {
                        continue; // This UUID remains quarantined; healthy players may still assemble.
                    }
                    if (!profiles.isReady(player.getUUID(), round)) continue;
                    var names = ADMITTED.get(server);
                    var participant = round.participants().get(player.getUUID());
                    if (participant != null && participant.role().isMonster()) {
                        if (participant.role() == ParticipantRole.MONSTER_LOBBY) profiles.enterMonsterLobby(player, round);
                        if (!player.getScoreboardName().equals(names.get(player.getUUID()))) {
                            names.put(player.getUUID(), player.getScoreboardName());
                            session.onOnline(player.getUUID(), player.getScoreboardName(), true);
                        }
                        continue;
                    }
                    if (round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING) {
                        if (participant != null && participant.role() == ParticipantRole.HUMAN_ACTIVE
                                && worlds != null && worlds.ready() && PlayerProfiles.isLocked(player)) {
                            profiles.admitCelebration(player, round, worlds.level(Level.OVERWORLD),
                                    Vec3.atBottomCenterOf(worlds.spawn()),
                                    level -> RoundWorldBundle.sameRound(activeWorlds.level(Level.OVERWORLD), level));
                        }
                        continue;
                    }
                    if (participant != null && participant.role() == ParticipantRole.HUMAN_ACTIVE
                            && worlds != null && worlds.ready() && PlayerProfiles.isLocked(player)) {
                        // The body unlocks once its journal write lands; the online report below follows then.
                        if (profiles.revivalBodyPending(player, round)) { revive(server, worlds, profiles, player, round); continue; }
                        if (!profiles.admit(player, round, arrival(server, worlds, round, participant),
                                level -> RoundWorldBundle.sameRound(activeWorlds.level(Level.OVERWORLD), level))) continue;
                        names.put(player.getUUID(), player.getScoreboardName());
                        session.onOnline(player.getUUID(), player.getScoreboardName(), true);
                        continue;
                    }
                    if (!player.getScoreboardName().equals(names.get(player.getUUID()))
                            || participant != null && participant.role() == ParticipantRole.HUMAN_ACTIVE
                                && !participant.online() && !PlayerProfiles.isLocked(player)) {
                        names.put(player.getUUID(), player.getScoreboardName());
                        session.onOnline(player.getUUID(), player.getScoreboardName(), true);
                    }
                }
                dev.rushorrot.storage.FullCheckpointRuntime.tick(server, session, worlds, profiles);
                ProgressRuntime.tick(server);
                LobbyRuntime.tick(server);
                automaticBooks(server);
                session.tick();
            } catch (RuntimeException error) { session.adapterFailure("世界／档案适配失败", error); }
            finally {
                try {
                    var round = session.snapshot().orElse(null);
                    dev.rushorrot.world.FarLandings.tick(server, WORLDS.get(server), session.state() == RoundSession.State.OPEN
                            && round != null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE));
                } catch (RuntimeException error) { LOGGER.error("Far landing preparation failed", error); }
                try { dev.rushorrot.pact.DuskPactRuntime.tick(server); }
                catch (RuntimeException error) { session.adapterFailure("黄昏契约状态更新失败", error); }
                // After the pact, so a shelter ending can wait for the pact's release title.
                try { dev.rushorrot.hunt.LateShelterRuntime.tick(server, session); }
                catch (RuntimeException error) { LOGGER.error("Late entrant shelter update failed", error); }
                // Every phase, including rotation and settling, so a round's end clears the list at once.
                try { dev.rushorrot.revival.TotemTab.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Revival totem TAB update failed", error); }
                // Every phase too, so the end of a round, a return to the lobby or a camp body sheds the totems' luck at once.
                try { dev.rushorrot.revival.TotemLuck.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Revival totem luck update failed", error); }
                // Every phase too, so a round's end, a change of dimension or a camp body takes the totems' bowties away at once.
                try { dev.rushorrot.locator.TotemWaypoints.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Revival totem waypoint update failed", error); }
                // Every phase too, so a round's end or an emptied End takes the End portals' bowties away at once; its
                // hints are offered before feedback renders.
                try { dev.rushorrot.locator.EndPortalWaypoints.tick(server); }
                catch (RuntimeException error) { LOGGER.error("End portal waypoint update failed", error); }
                // Entries are offered to the round, and their entrants' lines given, before feedback renders.
                try { dev.rushorrot.endportal.EndPortalEntries.tick(server); }
                catch (RuntimeException error) { LOGGER.error("End portal entry update failed", error); }
                // Every phase too: a spawner removed while the race does not run yet still counts, and the search's reads
                // go on. Before the markers, which may aim by the search.
                try { dev.rushorrot.fortress.FortressSpawners.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Nether fortress spawner update failed", error); }
                // Every phase too, so a round's end, leaving the nether or a change of role takes the fortresses' bowtie
                // away at once.
                try { dev.rushorrot.locator.FortressWaypoints.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Nether fortress waypoint update failed", error); }
                // Right after the markers, which asked it where each receiver's bowtie points; before feedback renders.
                try { dev.rushorrot.locator.TotemFortressGuide.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Fate totem fortress guide update failed", error); }
                // Observers follow the same committed phase; their hints also feed the action bar.
                try { dev.rushorrot.observe.Observation.tick(server); } catch (RuntimeException error) { LOGGER.error("Observation update failed", error); }
                // Before feedback renders: a stronghold's notice shares the action bar.
                try { dev.rushorrot.revival.StrongholdCompass.tick(server, session.snapshot().orElse(null), session); }
                catch (RuntimeException error) { LOGGER.error("Stronghold compass update failed", error); }
                // The altar's hints feed the same action bar, so it runs before feedback renders.
                try { session.snapshot().ifPresent(round -> dev.rushorrot.lobby.RevivalAltar.tick(server, round, session)); }
                catch (RuntimeException error) { LOGGER.error("Revival altar update failed", error); }
                // After the altar, whose bonus chest may spill, so the warning is offered with the chest's own line and
                // shows first; before feedback renders.
                try { dev.rushorrot.player.Spills.tick(server); }
                catch (RuntimeException error) { LOGGER.error("Spill warning update failed", error); }
                session.view().ifPresent(round -> dev.rushorrot.lobby.PlayerFeedback.tick(server, round, session));
                try { session.view().ifPresent(round -> dev.rushorrot.hunt.HuntBossBars.tick(server, round, session)); }
                catch (RuntimeException error) { LOGGER.error("Hunt boss bar update failed", error); }
                // Before feedback renders next tick: the bounty's notices share the action bar.
                try { session.view().ifPresent(round -> dev.rushorrot.bounty.BountyRuntime.tick(server, round)); }
                catch (RuntimeException error) { LOGGER.error("Bounty update failed", error); }
            }
        });
        // On the server thread before vanilla saves and removes the body; see PlayerDisconnects.
        dev.rushorrot.player.PlayerDisconnects.register((player, server, cause) -> {
            // Before the offline report below: a lit creeper's death, or a human's departure mid-fight, must reach the
            // round first.
            var session = SESSIONS.get(server);
            dev.rushorrot.monster.MonsterCreeper.disconnected(player);
            dev.rushorrot.combat.CombatDepartures.disconnected(player, cause, session == null ? null : session.snapshot().orElse(null));
            CelebrationRuntime.disconnected(player);
            dev.rushorrot.observe.Observation.disconnected(player);
            LobbyRuntime.disconnected(player);
            dev.rushorrot.record.RecordDesk.disconnected(player);
            dev.rushorrot.lobby.HumanEntry.disconnected(player);
            dev.rushorrot.lobby.RevivalAltar.disconnected(player);
            dev.rushorrot.notice.StatusBars.forget(player);
            dev.rushorrot.hunt.HuntBossBars.disconnected(player);
            dev.rushorrot.revival.TotemTab.disconnected(player);
            if (session != null) session.onOnline(player.getUUID(), player.getScoreboardName(), false);
            var admitted = ADMITTED.get(server);
            if (admitted != null) admitted.remove(player.getUUID());
            var profiles = PROFILES.get(server);
            if (profiles != null) profiles.onDisconnect(player);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(entity instanceof ServerPlayer player)) { dev.rushorrot.revival.DeedTracking.died(entity, source); return; }
            // Taken for every death, like the credit below, so that the next one never reads this one's.
            var epitaph = dev.rushorrot.death.DeathNarration.takeEpitaph(player);
            // Read before the credit, which forgets them: who else took part in a deployed monster's fall.
            var assailants = CombatRuntime.assailants(player.level(), player);
            // Resolved for every death so that the next body never inherits this one's memory.
            var killCredit = CombatRuntime.killCredit(player.level(), player, source);
            var session = SESSIONS.get(player.level().getServer());
            var round = session == null ? null : session.snapshot().orElse(null);
            if (round != null && CelebrationRuntime.successful(round)) {
                // Celebration deaths are never competitive: no hold, no capture, no life change.
                CelebrationRuntime.died(player);
                return;
            }
            var participant = round == null ? null : round.participants().get(player.getUUID());
            if (participant != null && participant.role() == ParticipantRole.HUMAN_ACTIVE
                    && RoundWorldBundle.owns(player.level())) {
                var profiles = PROFILES.get(player.level().getServer());
                if (profiles != null) profiles.holdDeath(player);
                // Every ended human life releases a revival totem. Its drop is prepared whoever it goes to: the engine's
                // judgement on commit, not this one, decides whether it lies at the body (issue #113).
                var drop = dev.rushorrot.revival.TotemDrops.prepareDrop(player, round, killCredit);
                // The mark is taken whatever the capture says, so a later death of the same body never reads it.
                boolean kept = KEPT.remove(player);
                var release = dev.rushorrot.core.round.TotemDrop.release(round, player.getUUID(), killCredit).orElse(null);
                // Only provisions: whether the head goes to the monster is the engine's own judgement on commit.
                var trophy = release instanceof dev.rushorrot.core.round.TotemDrop.Release.ToMonster
                        ? dev.rushorrot.revival.TrophyHead.of(player,
                                session.view().filter(view -> view.roundId().equals(round.roundId())).orElse(round),
                                epitaph.map(dev.rushorrot.death.DeathNarration.Epitaph::message)
                                        .orElseGet(() -> dev.rushorrot.revival.TrophyHead.plainEpitaph(participant.name())))
                        : Optional.<dev.rushorrot.core.round.Trophy>empty();
                // Reported first: the batch may commit before captureDeath returns.
                var report = new dev.rushorrot.lobby.CampArrivals.DeathReport(round.roundId(), player.getUUID(),
                        participant.lifeSequence(), killCredit, kept,
                        epitaph.filter(dev.rushorrot.death.DeathNarration.Epitaph::avenged).isPresent(), player.connection);
                boolean reported = dev.rushorrot.lobby.CampArrivals.report(player.level().getServer(), report);
                boolean captured = session.terminal().captureDeath(round.roundId(), player.getUUID(), participant.lifeSequence(),
                        participant.monsterDeploymentSequence(), CombatRuntime.currentBatch(player.level()).orElse(null), killCredit,
                        false, drop, trophy);
                if (reported && !captured) dev.rushorrot.lobby.CampArrivals.withdraw(player.level().getServer(), report);
                drop.ifPresent(spot -> dev.rushorrot.revival.TotemDrops.captured(player, round.roundId(), spot.token(), captured));
                // Told once the round took the death, in the words everybody was told it in.
                if (captured) epitaph.ifPresent(told -> RoundMoments.monsterKill(player, round, killCredit, told.message()));
                // A monster back in the camp learns what its cloud or slimes did; the totem would otherwise come from nowhere.
                if (captured) killCredit.ifPresent(credit -> dev.rushorrot.monster.MonsterLegacy.killed(
                        player.level().getServer(), credit, player,
                        release instanceof dev.rushorrot.core.round.TotemDrop.Release.ToMonster));
                // Nothing lies where a life that kept its belongings fell, so there is nothing to point back at.
                if (captured && !kept) dev.rushorrot.revival.FallenCompass.died(player, round.roundId(), participant.lifeSequence());
            } else if (participant != null && participant.role() == ParticipantRole.MONSTER_DEPLOYED
                    && RoundWorldBundle.owns(player.level())) {
                var profiles = PROFILES.get(player.level().getServer());
                if (profiles != null) profiles.holdDeath(player);
                // Whatever the death batch makes of it, this sortie ended in a fall: its camp stand-in shatters.
                dev.rushorrot.lobby.CampStandIns.fell(player);
                session.terminal().captureDeath(round.roundId(), player.getUUID(), participant.lifeSequence(), participant.monsterDeploymentSequence(),
                        CombatRuntime.currentBatch(player.level()).orElse(null), killCredit,
                        dev.rushorrot.monster.MonsterRoles.recentlyHurtByOtherPlayer(player), Optional.empty(), Optional.empty(), assailants);
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            if (alive || PlayerProfiles.celebrationRespawnInProgress()) return;
            var session = SESSIONS.get(newPlayer.level().getServer());
            var round = session == null ? null : session.snapshot().orElse(null);
            // Celebration replacements are placed by CelebrationRuntime; no life or lobby transition follows.
            if (round != null && CelebrationRuntime.successful(round)) return;
            var participant = round == null ? null : round.participants().get(newPlayer.getUUID());
            if (participant != null && participant.role().isExcluded()) {
                var profiles = PROFILES.get(newPlayer.level().getServer());
                if (profiles != null) profiles.onExcludedRespawn(oldPlayer, newPlayer, round);
            } else if (participant != null && participant.role() == ParticipantRole.MONSTER_LOBBY) {
                var profiles = PROFILES.get(newPlayer.level().getServer());
                if (profiles != null) profiles.onMonsterRespawn(oldPlayer, newPlayer, round);
            } else if (participant != null && RoundWorldBundle.owns(newPlayer.level())) {
                var profiles = PROFILES.get(newPlayer.level().getServer());
                if (profiles != null) profiles.onRespawn(newPlayer);
            }
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            DISCARD_NOTES.remove(server);
            dev.rushorrot.notice.SeasonNotices.stop(server);
            var session = SESSIONS.get(server);
            if (session == null) return;
            dev.rushorrot.admin.AdminAlerts.stop(server);
            try { dev.rushorrot.storage.RecoveryRuntime.stop(server); }
            catch (Exception error) { session.adapterFailure("在线恢复停服屏障失败", error); }
            session.prepareStop();
            dev.rushorrot.lobby.workshop.Workshop.stop(server);
            dev.rushorrot.permission.WorkshopRosters.stop(server);
            CelebrationRuntime.prepareStop(server);
            LobbyRuntime.prepareStop(server);
            var profiles = PROFILES.get(server);
            if (profiles != null) for (var player : server.getPlayerList().getPlayers()) {
                if (!profiles.manages(player)) continue;
                try { profiles.returnToLobby(player); }
                catch (RuntimeException error) { session.adapterFailure("正常停服档案封存失败", error); }
            }
            var recorder = RECORDINGS.get(server);
            if (recorder != null) try {
                var barrier = REPLAY_FLUSHES.get(server);
                if (barrier == null) {
                    var round = session.snapshot().orElseThrow();
                    barrier = RoundRelease.stopRecordings(recorder,
                            new OperationTag(round.roundId(), UUID.randomUUID(), round.version())).toCompletableFuture();
                }
                barrier.get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception error) { session.adapterFailure("正常停服回放保存未核验", error); }
            // Before the worlds are saved: the session's last commits below tell no listener (issue #113).
            dev.rushorrot.revival.TotemDrops.prepareStop(server);
            var worlds = WORLDS.remove(server);
            if (worlds != null) {
                try { worlds.shutdown(); }
                catch (RuntimeException error) { session.adapterFailure("正常停服世界保存失败", error); }
            }
            PROFILES.remove(server);
            if (profiles != null) {
                try { profiles.close(); }
                catch (Exception error) { session.adapterFailure("正常停服档案排空失败", error); }
                PlayerProfiles.uninstall(server);
            }
            ADMITTED.remove(server);
            LATE_ENTRANTS.remove(server);
            RELEASES.remove(server);
            RECORDINGS.remove(server);
            REPLAY_FLUSHES.remove(server);
            try { session.close(); }
            catch (Exception error) { LOGGER.error("Round stop flush failed; retain database and inspect diagnostics", error); }
            SESSIONS.remove(server);
            dev.rushorrot.participation.ParticipationControl.close(server);
            dev.rushorrot.observe.Observation.close(server);
            dev.rushorrot.storage.FullCheckpointRuntime.close(server);
            ProtectionRuntime.unconfigure(server);
            LobbyRuntime.unconfigure(server);
            TabListRuntime.unconfigure(server);
            dev.rushorrot.lobby.PlayerFeedback.close(server);
            dev.rushorrot.hunt.HuntBossBars.close(server);
            CelebrationRuntime.unconfigure(server);
            TAB_RECORDS.remove(server);
            dev.rushorrot.lobby.CampCrowning.unconfigure(server);
            BOOKS.remove(server);
            BOOK_ATTEMPTS.remove(server);
            ProgressRuntime.unconfigure(server);
            dev.rushorrot.bounty.BountyRuntime.close(server);
            CombatRuntime.unconfigure(server);
            dev.rushorrot.death.DeathNarration.unconfigure(server);
            dev.rushorrot.endportal.EndPortalEntries.unconfigure(server);
            dev.rushorrot.locator.EndPortalWaypoints.unconfigure(server);
            dev.rushorrot.locator.FortressWaypoints.unconfigure(server);
            dev.rushorrot.locator.TotemFortressGuide.unconfigure(server);
            dev.rushorrot.fortress.FortressSpawners.unconfigure(server);
            dev.rushorrot.fortress.FortressDiscoveries.close(server);
            dev.rushorrot.pact.DuskPactRuntime.close(server);
            dev.rushorrot.hunt.LateShelterRuntime.close(server);
            dev.rushorrot.lobby.HumanEntry.close(server);
            dev.rushorrot.lobby.RevivalAltar.close(server);
            dev.rushorrot.notice.StatusBars.close(server);
            dev.rushorrot.world.FarLandings.close(server);
            dev.rushorrot.lobby.pack.LobbyAdmin.shutdown(server);
            LobbyWorld.shutdown(server);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("ror")
                        .executes(context -> status(context.getSource()))
                        // Players enter only by standing in the assembly circle; operator entries live under /ror admin.
                        .then(Commands.literal("status").executes(context -> status(context.getSource())))));
        dev.rushorrot.admin.AdminPanel.install(ADMIN, SESSIONS::get);
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            var session = SESSIONS.get(server);
            if (session != null) {
                dev.rushorrot.admin.AdminAlerts.joined(handler.player, ADMIN.fault(server));
                dev.rushorrot.notice.SeasonNotices.joined(server, handler.player);
            }
            var discarded = DISCARD_NOTES.get(server);
            if (discarded != null) dev.rushorrot.admin.AdminAlerts.startupNote(handler.player, discarded);
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(ADMIN.attach(Commands.literal("ror"))));
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> dispatcher.register(
                HistoryCommands.attach(Commands.literal("ror")
                        .then(Commands.literal("read-book")
                                .executes(context -> readBook(context.getSource(), -1))
                                .then(Commands.argument("slot", IntegerArgumentType.integer(1, 36))
                                        .executes(context -> readBook(context.getSource(), IntegerArgumentType.getInteger(context, "slot") - 1)))),
                        SESSIONS::get, RoundRuntime::manualBook)));
    }

    /**
     * What a pass of the start-up triage left: whether the round the database held was given up, and, when an action
     * failed, why the competition must not open on this start, in plain words for the panel.
     */
    private record Triaged(boolean roundGivenUp, Optional<String> blocked) {}

    /**
     * Sets aside what of the competition data this start cannot carry on (see {@link dev.rushorrot.storage.CompetitionDataTriage}),
     * on {@code pass}'s side of the full checkpoint restore. An action that fails is logged and the start goes on with the
     * competition closed (the camp stays open): a rules change or a round in play given up halfway must never resume the
     * old round under the new build. Only a failed backup before a migration lets it open, as the migration checks
     * everything and rolls back whole.
     */
    private static Triaged triage(MinecraftServer server, dev.rushorrot.storage.CompetitionDataTriage.Pass pass) {
        var root = server.getWorldPath(LevelResource.ROOT);
        var clock = java.time.Clock.systemDefaultZone();
        var build = new dev.rushorrot.storage.CompetitionDataTriage.Build(dev.rushorrot.ModVersion.current(), dev.rushorrot.RulesVersion.version());
        try {
            var outcome = dev.rushorrot.storage.CompetitionDataTriage.triage(root, clock, pass, build,
                    failure -> LOGGER.error("比赛数据库无法读取，将备份后重新开始比赛", failure));
            outcome.ifPresent(done -> {
                LOGGER.warn("{}", done.logLine());
                done.notice().ifPresent(notice -> DISCARD_NOTES.put(server, notice));
            });
            return new Triaged(outcome.filter(dev.rushorrot.storage.CompetitionDataTriage.Outcome::roundGivenUp).isPresent(), Optional.empty());
        } catch (dev.rushorrot.storage.CompetitionDataTriage.MigrationBackupException failure) {
            LOGGER.error("{}；照常升级比赛战绩数据库：升级前会完整核对旧数据，出错整体回滚", failure.getMessage(), failure);
            return new Triaged(false, Optional.empty());
        } catch (Exception failure) {
            LOGGER.error("开服时整理旧比赛数据失败，这次开服不打开比赛（营地照常开放）；按原因处理（例如磁盘空间、世界目录的写权限）后重启服务器，"
                    + "会从中断处接着完成：{}", failure.getMessage(), failure);
            return new Triaged(false, Optional.of(dev.rushorrot.storage.CompetitionDataTriage.blockedSummary(failure)));
        }
    }

    /** {@code /ror}: a player reads the state in plain words, the console the diagnostic {@link #status(MinecraftServer)}. */
    private static int status(CommandSourceStack source) {
        var server = source.getServer();
        String text = source.getPlayer() == null ? status(server) : ADMIN.plainStatus(server);
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    /** Main-thread, read-only health access; no participation or world-ready bypass. */
    public static String recoveryNotice(MinecraftServer server) {
        var session = SESSIONS.get(server);
        return session == null ? "" : session.startupRecoveryMessage();
    }

    /** The diagnostic status, for the console, logs and tests: ids, versions and raw causes included. */
    public static String status(MinecraftServer server) {
        var session = SESSIONS.get(server);
        var worlds = WORLDS.get(server);
        return session == null ? DISABLED_STATUS : session.status()
                + " 大厅准备：" + LobbyWorld.status(server)
                + (worlds == null ? "" : " 世界准备：" + (worlds.ready() ? "已完成" : worlds.failure().orElse("进行中")));
    }

    public static Optional<RoundSession.State> sessionState(MinecraftServer server) {
        var session = SESSIONS.get(server);
        return session == null ? Optional.empty() : Optional.of(session.state());
    }

    /** The ready overworld of the session's current round, or null outside a formal round. */
    public static net.minecraft.server.level.ServerLevel formalOverworld(MinecraftServer server) {
        return formalLevel(server, Level.OVERWORLD);
    }

    /** The session's current round's ready level of {@code semantic} dimension, or null outside a formal round. */
    private static net.minecraft.server.level.ServerLevel formalLevel(MinecraftServer server,
            net.minecraft.resources.ResourceKey<Level> semantic) {
        var session = SESSIONS.get(server);
        var worlds = WORLDS.get(server);
        return session != null && worlds != null && worlds.ready()
                && session.snapshot().filter(r -> r.roundId().equals(worlds.roundId())).isPresent()
                ? worlds.level(semantic) : null;
    }

    public static Optional<RoundSnapshot> snapshot(MinecraftServer server) {
        var session = SESSIONS.get(server);
        return session == null ? Optional.empty() : session.snapshot();
    }

    /**
     * Reports that {@code player} did {@code note} (本轮事迹, docs/plan/复生补给解锁与商人对话.md 1.1), when it is a living,
     * verified human body in a round world whose life the round holds as an active human; anyone else's report is
     * dropped. Returns whether the deed is queued ({@link RoundSession#deed}). Never told to the player.
     */
    public static boolean deed(ServerPlayer player, dev.rushorrot.core.round.Deeds.Note note) {
        var session = SESSIONS.get(player.level().getServer());
        if (session == null || !RoundWorldBundle.owns(player.level()) || !PlayerProfiles.verifiedRoundBody(player)) return false;
        var round = session.snapshot().orElse(null);
        var life = round == null ? null : round.participants().get(player.getUUID());
        if (life == null || !life.online() || life.role() != ParticipantRole.HUMAN_ACTIVE) return false;
        return session.deed(round.roundId(), player.getUUID(), life.lifeSequence(), note);
    }

    public static boolean mutationPending(MinecraftServer server) {
        var session = SESSIONS.get(server);
        return session != null && session.mutationPending();
    }

    /** Native fight identity, actual END entity and first-kill state must all agree. */
    public static Optional<UUID> verifiedFirstDragon(RoundWorldBundle worlds, CombatEvent event) {
        if (!event.lethal() || worlds == null || !worlds.ready() || !worlds.roundId().equals(event.roundId())) return Optional.empty();
        var end = worlds.level(Level.END);
        var fight = end.getDragonFight();
        if (fight == null || fight.hasPreviouslyKilledDragon() || !event.victimId().equals(fight.dragonUUID())
                || !(end.getEntity(event.victimId()) instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)) {
            return Optional.empty();
        }
        return Optional.of(event.victimId());
    }

    private static boolean profileReady(ServerPlayer player) {
        var profiles = PROFILES.get(player.level().getServer());
        var session = SESSIONS.get(player.level().getServer());
        var round = session == null ? null : session.snapshot().orElse(null);
        return profiles != null && round != null && profiles.isReady(player.getUUID(), round);
    }

    /** T5 once for everybody and a T2 title; an administrator's own reason goes to gamemasters only. */
    private static void announceUnfinished(MinecraftServer server, dev.rushorrot.core.round.RoundResult result) {
        boolean aborted = result.kind() == dev.rushorrot.core.round.RoundResult.Kind.ABORTED;
        String reason = dev.rushorrot.core.record.RoundResultText.reason(result);
        String headline = aborted ? "本轮已中止" : "挑战失败";
        dev.rushorrot.notice.Notices.broadcast(server, dev.rushorrot.notice.Notices.key(headline) + "：" + reason + "。所有人回到营地，稍后开始新一轮");
        for (var player : server.getPlayerList().getPlayers()) dev.rushorrot.notice.Notices.title(player, headline, aborted ? "" : reason);
        if (aborted) dev.rushorrot.notice.Notices.operators(server, result.reason().equals(dev.rushorrot.core.round.RoundResult.UNRESUMABLE)
                ? "这一轮在故障后无法自动续局，服务器已自动作废；需要改判时可修正或作废这条历史记录"
                : "中止原因：" + result.reason());
    }

    /** Titles for the celebration are sent by {@link CelebrationRuntime} once everybody stands at the pool. */
    private static void announceCompleted(MinecraftServer server, RoundSnapshot after) {
        String time = "用时 " + dev.rushorrot.notice.Notices.key(dev.rushorrot.notice.Notices.clock(after.challengeMillis()));
        var winner = after.result().winner() == null ? null : after.participants().get(after.result().winner());
        dev.rushorrot.notice.Notices.broadcast(server, winner == null
                ? "末影龙已被击败，挑战成功！胜者有待管理员核实 · " + time
                : dev.rushorrot.notice.Notices.name(winner.name()) + " 击败了末影龙，挑战成功！" + time);
    }

    private static void applyPlayers(MinecraftServer server, String eventType, RoundSnapshot before, RoundSnapshot after) {
        // First, as the commit is already durable: whatever applying it to the players does next, its moments stand.
        RoundMoments.committed(server, before, after);
        dev.rushorrot.participation.ParticipationControl.reconcile(server);
        for (var p : after.participants().values()) {
            var previous = before.participants().get(p.id());
            var player = server.getPlayerList().getPlayer(p.id());
            if (player != null && p.role().isExcluded() && (previous == null || previous.role() != p.role()))
                dev.rushorrot.notice.Notices.personal(player, p.role() == ParticipantRole.DISQUALIFIED
                        ? "你已被取消本轮参赛资格，下一轮恢复"
                        : "你已被管理员移出本轮，下一轮恢复参赛资格");
        }
        refreshTab(server, true);
        dev.rushorrot.pact.DuskPactRuntime.tick(server);
        if (before.result() == null && CelebrationRuntime.successful(after)) CelebrationRuntime.start(server, after);
        dev.rushorrot.revival.TotemDrops.onCommitted(server, eventType, before, after);
        dev.rushorrot.revival.TotemHerald.onCommitted(server, eventType, before, after, SESSIONS.get(server).committedTotemReleases());
        SESSIONS.get(server).committedEndPortalEntry().ifPresent(entry ->
                dev.rushorrot.endportal.EndPortalEntries.committed(server, entry.playerId(), entry.place(), before, after));
        dev.rushorrot.locator.EndPortalWaypoints.committed(server, before, after);
        dev.rushorrot.fortress.FortressDiscoveries.committed(server, before, after);
        LobbyRuntime.onCommitted(server, before, after);
        // A result settles the round into the records in the same commit, and may crown a new champion or winner.
        if (!before.roundId().equals(after.roundId()) || !java.util.Objects.equals(before.result(), after.result()))
            dev.rushorrot.lobby.LobbyInteractions.recordsChanged(server);
        dev.rushorrot.lobby.CampTrades.onCommitted(server, before, after);
        if (!before.roundId().equals(after.roundId())) {
            CelebrationRuntime.nextRound(server);
            WORLDS.remove(server);
            RELEASES.remove(server);
            REPLAY_FLUSHES.remove(server);
            ADMITTED.get(server).clear();
            BOOK_ATTEMPTS.get(server).clear();
            return;
        }
        if (before.result() == null && after.result() != null) {
            if (after.result().kind() != dev.rushorrot.core.round.RoundResult.Kind.COMPLETED) {
                var profiles = PROFILES.get(server);
                if (profiles != null) for (var player : server.getPlayerList().getPlayers()) {
                    // Whoever builds in a workshop draft has no body in this round and stays there.
                    if (profiles.manages(player)) profiles.returnFromRound(player);
                }
                announceUnfinished(server, after.result());
                return;
            }
            announceCompleted(server, after);
        }
        if (after.phase() != RoundPhase.RUNNING && after.phase() != RoundPhase.RESCUE) return;
        var worlds = WORLDS.get(server);
        var profiles = PROFILES.get(server);
        if (worlds == null || profiles == null || !worlds.ready()) return;
        for (var participant : after.participants().values()) {
            var previous = before.participants().get(participant.id());
            if (participant.role() == ParticipantRole.HUMAN_ACTIVE && (previous == null || previous.role() == ParticipantRole.LOBBY)
                    && (before.phase() == RoundPhase.RUNNING || before.phase() == RoundPhase.RESCUE))
                LATE_ENTRANTS.get(server).put(participant.id(), after.roundId());
            var player = server.getPlayerList().getPlayer(participant.id());
            if (player == null || !profiles.isReady(participant.id(), after)) continue;
            if (participant.role() == ParticipantRole.HUMAN_ACTIVE && PlayerProfiles.isLocked(player)
                    && (previous == null || previous.role() == ParticipantRole.MONSTER_LOBBY || previous.role() == ParticipantRole.LOBBY
                        || !previous.online())) {
                boolean revived = previous != null && previous.role() == ParticipantRole.MONSTER_LOBBY
                        || profiles.revivalBodyPending(player, after);
                boolean admitted = revived
                        ? revive(server, worlds, profiles, player, after)
                        : profiles.admit(player, after, arrival(server, worlds, after, participant),
                            level -> RoundWorldBundle.sameRound(worlds.level(Level.OVERWORLD), level));
                if (!admitted) {
                    throw new IllegalStateException("已提交参与者的档案无法入场：" + participant.id());
                }
                if (!participant.online() && profiles.isReady(player.getUUID(), after) && !PlayerProfiles.isLocked(player))
                    SESSIONS.get(server).onOnline(player.getUUID(), player.getScoreboardName(), true);
            }
        }
    }

    /**
     * Builds the body of an altar-revived life far out in the wild. Also the way in for a revival whose body was never
     * built (#72): a reconnect after a disconnect or restart between the commit and this call, which also lands with
     * the altar's totem pop and blessing, as the revival it is.
     */
    private static boolean revive(MinecraftServer server, RoundWorldBundle worlds, PlayerProfiles profiles,
            ServerPlayer player, RoundSnapshot round) {
        if (!profiles.revive(player, round, () -> dev.rushorrot.world.FarLandings.take(server, worlds, player.getUUID()))) return false;
        dev.rushorrot.lobby.RevivalAltar.expectArrival(server, player.getUUID(), round.roundId(),
                round.participants().get(player.getUUID()).lifeSequence());
        return true;
    }

    /** An opening life scatters like vanilla's first join; a mid-round one lands far out, away from any spawn camp. */
    private static java.util.function.Supplier<dev.rushorrot.world.NativeScatter.Arrival> arrival(MinecraftServer server,
            RoundWorldBundle worlds, RoundSnapshot round, dev.rushorrot.core.round.Participant participant) {
        boolean late = round.roundId().equals(LATE_ENTRANTS.get(server).get(participant.id())) || participant.joinedAtChallengeNanos() > 0;
        return () -> late
                ? dev.rushorrot.world.FarLandings.take(server, worlds, participant.id())
                : dev.rushorrot.world.NativeScatter.opening(worlds.level(Level.OVERWORLD), worlds.spawn());
    }

    private static void refreshTab(MinecraftServer server, boolean immediate) {
        var session = SESSIONS.get(server);
        var tab = TabListRuntime.get(server).orElse(null);
        var record = TAB_RECORDS.get(server);
        if (session != null && tab != null) session.view().ifPresent(round ->
                tab.refresh(server, round, session.endEntrants(), session.problem(),
                        record == null ? java.util.OptionalLong.empty() : record.forRound(round.roundId()), immediate));
    }

    private static void manualBook(CommandSourceStack source, UUID roundId) {
        var player = source.getPlayer();
        if (player != null) manualBook(player, roundId, refusal -> refusal.ifPresent(text -> dev.rushorrot.notice.Notices.refuse(player, text)));
    }

    /**
     * Hands {@code player} a copy of {@code roundId}'s report, from the record desk or by command: a manual copy, which
     * stays in the inventory whatever automatic reports come later. {@code answer} runs on the server thread while that
     * body is still online: empty once the book is in the inventory (the page-turn sound has played), otherwise the
     * player-facing reason there is none. The caller decides where to show it.
     */
    public static void manualBook(ServerPlayer player, UUID roundId, java.util.function.Consumer<Optional<String>> answer) {
        var server = player.level().getServer();
        var service = BOOKS.get(server);
        var session = SESSIONS.get(server);
        if (service == null || session == null || !canReceiveBook(player)) {
            answer.accept(Optional.of("现在还不能领书，稍等片刻")); return;
        }
        var round = session.snapshot().orElseThrow();
        service.manual(player.getUUID(), roundId,
                new OperationTag(round.roundId(), UUID.randomUUID(), round.version())).whenComplete((result, error) -> {
            if (SESSIONS.get(server) != session || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
            if (error != null) LOGGER.warn("Manual history book claim for {} failed", player.getUUID(), error);
            var status = error == null ? result.status() : HistoryBookService.Status.RETRYABLE_FAILURE;
            if (status == HistoryBookService.Status.DELIVERED || status == HistoryBookService.Status.ALREADY_DELIVERED) {
                pageTurn(player);
                answer.accept(Optional.empty());
            } else manualBookRefusal(status).ifPresent(text -> answer.accept(Optional.of(text)));
        });
    }

    private static int readBook(CommandSourceStack source, int slot) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var player = source.getPlayerOrException();
        if (!canReceiveBook(player)) {
            source.sendFailure(Component.literal("档案核验完成后可读取历史书。")); return 0;
        }
        if (!BookReader.open(player, slot)) {
            source.sendFailure(Component.literal("指定格位没有历史书。请到战绩台选择轮次领取。")); return 0;
        }
        return 1;
    }

    public static boolean lobbyBookReady(ServerPlayer player) {
        var server = player.level().getServer();
        var session = SESSIONS.get(server);
        var round = session == null ? null : session.snapshot().orElse(null);
        if (round == null || session.state() != RoundSession.State.OPEN || !profileReady(player)
                || !LobbyWorld.isLobby(player.level())) return false;
        return (round.phase() == RoundPhase.PREPARING || round.phase() == RoundPhase.WAITING
                || round.phase() == RoundPhase.COUNTDOWN || round.phase() == RoundPhase.RUNNING
                || round.phase() == RoundPhase.RESCUE || round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING
                || round.phase() == RoundPhase.RECOVERY_REQUIRED)
                && PlayerProfiles.verifiedLobbyBody(player);
    }

    /**
     * Walking around camp is separate from the competition: a verified lobby body keeps moving while the round is
     * quarantined or the session has failed, as nothing it does there reaches the round (every facility that would
     * checks the session itself). Only a recheck or a checkpoint restore, which replaces the bodies, holds them still.
     */
    public static boolean lobbyMovementAllowed(ServerPlayer player) {
        var server = player.level().getServer();
        var session = SESSIONS.get(server);
        var profiles = PROFILES.get(server);
        if (session == null || profiles == null || session.admissionReserved(player.getUUID())
                || !profiles.manages(player) || !LobbyWorld.isLobby(player.level())
                || session.snapshot().filter(round -> profiles.isReady(player.getUUID(), round)).isEmpty()) return false;
        return session.state() == RoundSession.State.OPEN
                || session.state() == RoundSession.State.FAILED && PlayerProfiles.verifiedLobbyBody(player);
    }

    /** The camp's competitive displays (courtyard models, vaults, the witch): a lobby body of a healthy, open round. */
    public static boolean lobbyActivityAllowed(ServerPlayer player) {
        var server = player.level().getServer();
        var session = SESSIONS.get(server);
        var profiles = PROFILES.get(server);
        return session != null && session.state() == RoundSession.State.OPEN
                && !session.admissionReserved(player.getUUID())
                && profiles != null && profiles.manages(player) && LobbyWorld.isLobby(player.level())
                && session.snapshot().filter(round -> round.phase() != RoundPhase.RECOVERY_REQUIRED
                    && profiles.isReady(player.getUUID(), round)).isPresent();
    }

    /** Administrative spectators stay outside the roster and may visit only this ready generation. */
    public static boolean administrativeSpectatingAllowed(ServerPlayer player, net.minecraft.server.level.ServerLevel destination) {
        var server = player.level().getServer();
        var session = SESSIONS.get(server);
        var worlds = WORLDS.get(server);
        if (session == null || session.state() != RoundSession.State.OPEN || session.admissionReserved(player.getUUID())
                || worlds == null || !worlds.ready() || !LobbyWorld.open(server).ready()) return false;
        var round = session.snapshot().orElse(null);
        if (round == null || (round.phase() != RoundPhase.WAITING && round.phase() != RoundPhase.COUNTDOWN
                && round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE)) return false;
        if (rosterBound(round, player.getUUID())) return false;
        return LobbyWorld.isLobby(destination)
                || RoundWorldBundle.sameRound(worlds.level(Level.OVERWORLD), destination);
    }

    /** On this round's roster beyond waiting in camp: prepared, entered once or joined mid-way (and not excluded). */
    private static boolean rosterBound(RoundSnapshot round, UUID playerId) {
        var participant = round.participants().get(playerId);
        return participant != null && !participant.role().isExcluded()
                && (participant.role() != ParticipantRole.LOBBY || participant.ready()
                    || participant.lifeSequence() != 0 || participant.joinedAtChallengeNanos() >= 0);
    }

    /**
     * Why a builder may not stay in a workshop draft right now (design 11.2, 11.3); empty when it may. The workshop is
     * a world beside the round's: it stays open through a challenge, its end and the rotation to the next round, to
     * whoever stood in camp when they went in, a camp monster between sorties included. It closes only while the
     * session cannot leave a body out of its hands (paused, failed or recovering). Whoever the round is about to move
     * (ready in the assembly zone, joining, being struck from the roster) or already holds in its worlds may not stay.
     */
    public static Optional<String> buildingRefusal(ServerPlayer player) {
        var session = SESSIONS.get(player.level().getServer());
        var round = session == null ? null : session.snapshot().orElse(null);
        if (round == null || session.state() != RoundSession.State.OPEN || round.phase() == RoundPhase.RECOVERY_REQUIRED)
            return Optional.of("比赛暂停中，工坊不开放");
        if (dev.rushorrot.participation.ParticipationControl.pending(player)) return Optional.of("你的参赛状态正在变更，稍后再进工坊");
        var participant = round.participants().get(player.getUUID());
        if (session.admissionReserved(player.getUUID())
                || participant != null && participant.role() == ParticipantRole.LOBBY && participant.ready())
            return Optional.of("你已准备参赛，先走出集结区");
        if (participant != null && !participant.role().isExcluded()
                && participant.role() != ParticipantRole.LOBBY && participant.role() != ParticipantRole.MONSTER_LOBBY)
            return Optional.of("你正在挑战中，回到营地后再进工坊");
        return Optional.empty();
    }

    /**
     * Why a camp body may not step into a workshop draft right now; empty when it may. Everything that sends a builder
     * back ({@link #buildingRefusal}), and the rotation itself: for those seconds the camp bodies are being sealed and
     * then reset for the next round, and one that left in the middle would come back to finish that anyway.
     */
    public static Optional<String> enteringWorkshopRefusal(ServerPlayer player) {
        var refusal = buildingRefusal(player);
        if (refusal.isPresent()) return refusal;
        return snapshot(player.level().getServer()).filter(round -> round.phase() == RoundPhase.ROTATING)
                .map(round -> "正在换到下一轮，工坊稍后再开");
    }

    private static boolean canReceiveBook(ServerPlayer player) {
        if (lobbyBookReady(player)) return true;
        var session = SESSIONS.get(player.level().getServer());
        return session != null && !session.competitionLocked() && profileReady(player) && !PlayerProfiles.isLocked(player);
    }

    private static void automaticBooks(MinecraftServer server) {
        var session = SESSIONS.get(server);
        var service = BOOKS.get(server);
        var attempts = BOOK_ATTEMPTS.get(server);
        if (session == null || service == null || attempts == null) return;
        var round = session.snapshot().orElseThrow();
        long now = System.nanoTime();
        attempts.keySet().removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        long active = attempts.values().stream().filter(BookAttempt::inFlight).count();
        for (var player : server.getPlayerList().getPlayers()) {
            if (active >= 4 || !lobbyBookReady(player)) continue;
            var attempt = attempts.computeIfAbsent(player.getUUID(), id -> new BookAttempt());
            if (!attempt.due(now)) continue;
            attempt.begin();
            active++;
            service.automatic(player.getUUID(), round.sequence(),
                    new OperationTag(round.roundId(), UUID.randomUUID(), round.version())).whenComplete((result, error) -> {
                if (BOOK_ATTEMPTS.get(server) != attempts || attempts.get(player.getUUID()) != attempt) return;
                // Failures retry silently every five seconds; only their log says why.
                if (error != null) LOGGER.debug("Automatic history book for {} will retry", player.getUUID(), error);
                attempt.settle(error == null ? result.status() : null, System.nanoTime());
                if (error != null) return;
                if (server.getPlayerList().getPlayer(player.getUUID()) != player) return;
                // Named by its round: the book outlives the moment it arrives.
                String report = result.book().map(book -> "第 " + book.sequence() + " 轮战报").orElse("战报");
                if (result.status() == HistoryBookService.Status.DELIVERED) {
                    pageTurn(player);
                    dev.rushorrot.notice.Notices.hint(player, dev.rushorrot.notice.Notices.key(report) + " 放进了你的背包");
                } else if (result.status() == HistoryBookService.Status.INVENTORY_FULL && !attempt.fullNotified) {
                    // Retries go on unseen, so this one stays readable in chat.
                    dev.rushorrot.notice.Notices.personal(player, "背包满了，" + report + "没能放进去。空出一格后会自动补发");
                    attempt.fullNotified = true;
                }
            });
        }
    }

    /** Why a claim at the record desk gave no book; empty when nothing needs saying (the player left). */
    private static Optional<String> manualBookRefusal(HistoryBookService.Status status) {
        return Optional.ofNullable(switch (status) {
            case DELIVERED, ALREADY_DELIVERED, OFFLINE -> null;
            case INVENTORY_FULL -> "背包满了，空出一格再来领";
            case RATE_LIMITED -> "领得太快了 · " + dev.rushorrot.notice.Notices.key(HistoryBookService.MANUAL_COOLDOWN_NANOS / 1_000_000_000L) + " 秒后再试";
            case NO_HISTORY -> "这一轮还没有战绩";
            case BUSY -> "正在取书，稍等片刻";
            case STALE_SCOPE -> "战绩台的记录有更新，重新打开再领";
            case RETRYABLE_FAILURE -> "没能领到战报，稍后再试";
        });
    }

    /** A book arriving in the inventory sounds like one; the item itself is the confirmation. */
    private static void pageTurn(ServerPlayer player) {
        if (player.connection != null) player.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvents.BOOK_PAGE_TURN), net.minecraft.sounds.SoundSource.PLAYERS,
                player.getX(), player.getY(), player.getZ(), 1f, 1f, 0));
    }
    /**
     * After a records change (an owner's revision can make a new edition of the latest round), every player in camp
     * looks for their report again: a new edition is a new automatic claim, delivered in place of the old report.
     */
    static void recheckBooks(MinecraftServer server) {
        var attempts = BOOK_ATTEMPTS.get(server);
        if (attempts == null) return;
        attempts.values().forEach(BookAttempt::recheck);
    }

    /** One player's automatic report: when to ask the service again, and whether the answer settled it. */
    static final class BookAttempt {
        static final long RETRY_NANOS = 5_000_000_000L;
        private boolean inFlight; private boolean done; private boolean recheck; boolean fullNotified; private long retryAt;

        boolean inFlight() { return inFlight; }
        boolean due(long now) { return !done && !inFlight && now >= retryAt; }
        void begin() { inFlight = true; recheck = false; }

        /** {@code status} is the service's answer, null when the attempt failed. */
        void settle(HistoryBookService.Status status, long now) {
            inFlight = false;
            retryAt = now + RETRY_NANOS;
            // A revision while this attempt ran may have made a newer edition: then the next tick looks again.
            done = !recheck && (status == HistoryBookService.Status.DELIVERED || status == HistoryBookService.Status.ALREADY_DELIVERED
                    || status == HistoryBookService.Status.NO_HISTORY);
        }

        /** The records changed: look again at once, and say again if the inventory is full. */
        void recheck() { done = false; recheck = true; fullNotified = false; retryAt = 0; }
    }

    /** Integration seam: an installed recorder must verify its final writes before world release. */
    public static void installReplay(MinecraftServer server, ReplayPort recordings) {
        if (!server.isSameThread()) throw new IllegalStateException("回放适配器必须在服务端主线程安装");
        if (RELEASES.containsKey(server)) throw new IllegalStateException("轮换已开始，不能更换回放适配器");
        RECORDINGS.put(server, java.util.Objects.requireNonNull(recordings));
    }

    private static void rotate(MinecraftServer server, RoundSession session, RoundSnapshot round,
            RoundWorldBundle worlds, PlayerProfiles profiles) {
        var release = RELEASES.get(server);
        if (release != null) {
            if (!release.isDone()) return;
            release.join(); // Any failed recorder/save retains this round and enters the failure gate.
            session.rotationReady(round.roundId());
            return;
        }
        if (session.mutationPending()) return;
        if (worlds != null && !worlds.ready()) {
            if (worlds.failure().isPresent()) throw new IllegalStateException("原轮世界仍有故障，禁止跳过安全释放：" + worlds.failure().orElseThrow());
            return;
        }
        for (var player : server.getPlayerList().getPlayers()) {
            if (profiles.manages(player) && profiles.failure(player.getUUID()).isPresent()) {
                throw new IllegalStateException("轮换档案封存失败：" + profiles.failure(player.getUUID()).orElseThrow());
            }
            if (profiles.manages(player)) profiles.returnFromRound(player);
            else if (worlds != null && RoundWorldBundle.sameRound(worlds.level(Level.OVERWORLD), player.level())) {
                PlayerProfiles.standUp(player); player.closeContainer();
                var lobby = LobbyWorld.open(server);
                var spawn = lobby.ready() ? lobby.landingSpot(dev.rushorrot.core.lobby.plan.Landing.CENTRAL).position() : lobby.holdingSpawn();
                player.teleportTo(lobby.holdingLevel(), spawn.x, spawn.y, spawn.z,
                        java.util.Set.of(), 0, 0, true);
                player.setGameMode(net.minecraft.world.level.GameType.ADVENTURE);
            }
        }
        // Do not replace the old profile generation while its survival suspension is still being written. A builder
        // has none pending: it may even have entered its draft rounds ago.
        if (server.getPlayerList().getPlayers().stream().anyMatch(player -> profiles.manages(player)
                && !profiles.settled(player.getUUID(), round))) return;
        if (worlds == null) {
            // Do not recreate terrain or simulate an uncertain world merely to retire it.
            for (var level : server.getAllLevels()) {
                for (String dimension : java.util.List.of("overworld", "nether", "end")) {
                    if (level.dimension().identifier().toString().equals(RoundWorldPaths.identifier(round.roundId(), dimension))) {
                        throw new IllegalStateException("恢复轮次仍有已加载原生维度，拒绝当作关闭世界轮换");
                    }
                }
            }
        }
        var completion = new CompletableFuture<Void>();
        RELEASES.put(server, completion);
        var recorder = RECORDINGS.get(server);
        if (recorder == null) LOGGER.info("Round {}: replay integration is disabled; no recording is claimed", round.roundId());
        var tag = new OperationTag(round.roundId(), UUID.randomUUID(), round.version());
        var recordingBarrier = recorder == null ? CompletableFuture.<Void>completedFuture(null)
                : RoundRelease.stopRecordings(recorder, tag).toCompletableFuture();
        REPLAY_FLUSHES.put(server, recordingBarrier);
        RoundRelease.releaseAfterRecordings(recordingBarrier, MainThreadExecutor.forServer(server),
                () -> SESSIONS.get(server) == session && WORLDS.get(server) == worlds
                        && session.state() == RoundSession.State.OPEN
                        && session.snapshot().orElseThrow().roundId().equals(round.roundId()),
                () -> worlds != null ? worlds.saveAndClose() : CompletableFuture.runAsync(() -> {
                    try { ClosedWorlds.verifyRetained(server.getWorldPath(LevelResource.ROOT), round); }
                    catch (java.io.IOException error) { throw new java.util.concurrent.CompletionException(error); }
                }))
                .whenComplete((ignored, error) -> {
                    if (error == null) completion.complete(null); else completion.completeExceptionally(error);
                });
    }

    private static final String DISABLED_STATUS =
            "比赛模式已被服务端启动参数 -Dror.competition.enabled=false 关闭；去掉该参数即可启用独立世界／档案。";
}
