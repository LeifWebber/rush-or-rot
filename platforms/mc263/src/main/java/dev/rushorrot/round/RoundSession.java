package dev.rushorrot.round;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.HumanThreat;
import dev.rushorrot.core.round.HuntPressure;
import dev.rushorrot.core.round.Sortie;
import dev.rushorrot.core.round.Refusal;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import dev.rushorrot.core.round.RoundTransition;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.DragonDeathArbiter;
import dev.rushorrot.core.round.RoundDeath;
import dev.rushorrot.core.round.TotemDropSpot;
import dev.rushorrot.core.round.Trophy;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.persistence.CommitResult;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import dev.rushorrot.persistence.EvidenceWrite;
import dev.rushorrot.storage.StorageFailure;
import dev.rushorrot.core.record.ProgressWrite;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.Career;
import dev.rushorrot.core.record.Champion;
import dev.rushorrot.core.record.RoundCard;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.record.BookClaim;
import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import java.util.List;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Main-thread arbiter plus one SQLite worker. Platform gates must verify worlds
 * and player profiles before participation is enabled.
 */
public final class RoundSession implements AutoCloseable {
    public enum State { OPENING, OPEN, FAILED, RECHECKING, CLOSED }
    /**
     * {@code message} is diagnostic text for logs and administrator commands. Player-facing code must word a
     * rejection from {@code refusal} (see {@code dev.rushorrot.notice.Replies}), never show {@code message}.
     */
    public record Reply(boolean success, String message, Refusal refusal) {
        public Reply {
            Objects.requireNonNull(message);
            if (success != (refusal == null)) throw new IllegalArgumentException("Only a rejection carries a refusal");
        }
        public Reply(boolean success, String message) { this(success, message, success ? null : Refusal.REJECTED); }
        public static Reply refused(Refusal refusal, String message) { return new Reply(false, message, refusal); }
    }

    private static final long CHECKPOINT_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** Queued critical events beyond this fail the session (keep the save and stop the competition). */
    private static final int EVENT_BUDGET = 256;
    /**
     * Player requests waiting in {@link #events} beyond this are refused {@link Refusal#BUSY} on arrival instead of
     * queued. They are not critical: a player repeating a request while a write is slow must never fail the session.
     */
    private static final int REQUEST_BUDGET = 64;
    private static final String ADAPTERS_PENDING =
            "世界准备与玩家档案适配器尚未接通，暂不能加入或就绪。";

    private final MonotonicClock clock;
    private final Path database;
    private final Executor callbacks;
    private final BiConsumer<String, Throwable> diagnostics;
    private final Supplier<Difficulty> serverDifficulty;
    private final Difficulty firstRoundDifficulty;
    /**
     * The rules this build plays by, before a round's difficulty: every new round starts from them and every saved round
     * is read back onto them. {@link RulesConfig#defaults()} except in a test that runs a session on variant rules.
     */
    private final RulesConfig baseRules;
    private final ExecutorService io;
    private final CompletableFuture<Loaded> opening;
    private final Map<UUID, String> online = new LinkedHashMap<>();
    // The newest connection report each player still has waiting in {@link #events}; see onOnline.
    private final Map<UUID, ConnectionReport> queuedConnections = new LinkedHashMap<>();
    // Assigned and used only by the single IO worker.
    private SqliteRoundStore store;
    private final String modVersion;
    private State state = State.OPENING;
    private RoundEngine engine;
    private String problem = "";
    private boolean stopping;
    private boolean unsupportedPhase;
    private boolean adaptersReady;
    // A clean restart makes saved sessions offline without a player choosing to leave.
    // Hold only that countdown until a saved ready UUID passes the profile/online gate.
    private boolean recoveringCountdown;
    private long eventTime = Long.MIN_VALUE;
    // Critical events and player requests in arrival order; drained one durable write at a time (drainEvent).
    private final ArrayDeque<QueuedEvent> events = new ArrayDeque<>();
    // Set while drainEvent runs: a reply or a write completing on this thread may queue more, and the running loop takes it.
    private boolean draining;
    private BiConsumer<RoundSnapshot, RoundSnapshot> committedListener = (before, after) -> {};
    private String committedEventType = "";
    /** A human's entry into the End through the overworld's End portal centred on {@code place} (末地传送门公布). */
    public record EndPortalEntered(UUID playerId, dev.rushorrot.core.round.EndPortalPlace place) {}
    // The End portal entries proposed and not yet committed or refused, by event id; the one committing is named to the
    // commit listener (committedEndPortalEntry).
    private final java.util.Map<UUID, EndPortalEntered> endPortalProposals = new java.util.HashMap<>();
    private EndPortalEntered committedEndPortalEntry;
    // Per-hit monster damage is summed here and committed about once per second, never per hit.
    // The bounty weight is fixed when the hit lands, so a killing blow keeps the stars its victim died with.
    // Hits are kept in order: the per-human cap counts the earliest damage first, so only consecutive hits on the
    // same victim at the same weight are summed; a hit at another weight opens a new run.
    private record DamageKey(UUID round, UUID owner, int life, int sortie, UUID victim, int bountyPermille, long run) {
        RoundEngine.DamageCoins coins(DamageTally tally) {
            return new RoundEngine.DamageCoins(owner, life, sortie, victim, bountyPermille, tally.milli(), tally.gatherHits());
        }
    }
    private record DamageRun(UUID round, UUID owner, int life, int sortie, UUID victim) {}
    /** A run's summed milli-health and the hits among them the skeleton's gathering may count. */
    private record DamageTally(long milli, int gatherHits) {
        DamageTally plus(DamageTally other) {
            return new DamageTally(Math.addExact(milli, other.milli), Math.addExact(gatherHits, other.gatherHits));
        }
    }
    private final Map<DamageKey, DamageTally> damageCoins = new LinkedHashMap<>();
    private final Map<DamageRun, DamageKey> openRuns = new java.util.HashMap<>();
    private long nextRun;
    // Flushed credit still waiting in the event queue; applying its event moves it into the pending transition.
    private final List<RoundEngine.QueuedDamageCoins> queuedDamage = new java.util.ArrayList<>();
    private long lastDamageFlushNanos;
    private static final long DAMAGE_FLUSH_NANOS = 1_000_000_000L;
    private long lastCheckpointNanos;
    private RoundTransition pendingTransition;
    private CompletableFuture<CommitResult> pendingWrite;
    private int evidencePending;
    private volatile Throwable evidenceFailure;
    private CombatEvent terminalCandidate;
    private UUID firstDragonId;
    private dev.rushorrot.core.record.FinisherLook terminalFinisher;
    private boolean terminalQueued;
    private final Map<UUID, Map<UUID, RoundDeath>> deathBatches = new LinkedHashMap<>();
    private record DeathIdentity(int life, int deployment) {}
    private final Map<UUID, DeathIdentity> capturedDeaths = new LinkedHashMap<>();
    // In-place revivals already performed in the world, per (player, life), whose TOTEM_SAVE event has not committed;
    // and the queued event of each with the revival totem it dropped, if any, released on that event's commit callback
    // whatever its outcome.
    private record TotemSaveKey(UUID player, int life) {}
    private record TotemSaveEvent(TotemSaveKey key, Optional<UUID> drop) {}
    private final Map<TotemSaveKey, Integer> totemSaves = new LinkedHashMap<>();
    private final Map<UUID, TotemSaveEvent> totemSaveEvents = new LinkedHashMap<>();
    private CompletableFuture<CommitResult> pendingRotationWrite;
    private RoundSnapshot pendingNextRound;
    private Long shutdownBoundary;
    private int progressPending;
    private int queriesPending;
    private long endEntrants;
    private Runnable recordsChanged = () -> {};
    private CompletableFuture<CommitResult> pendingAdminWrite;
    private Long adminBoundary;
    private Long failureBoundary;
    private CompletableFuture<Loaded> pendingRecoveryWrite;
    private final boolean restoredFullCheckpoint;
    private String startupRecoveryMessage;
    private boolean fullCheckpointSaving;
    private long fullCheckpointStartedNanos;
    private boolean fullCheckpointCaptured;
    private boolean fullCheckpointResumePending;

    /**
     * serverDifficulty is read when each new round is created; null keeps the base rules' own difficulty (e.g. peaceful servers).
     * modVersion is recorded with each settled round; the caller supplies it so the session never needs a loader.
     */
    public RoundSession(Path database, MonotonicClock clock, Executor callbacks,
            BiConsumer<String, Throwable> diagnostics, boolean restoredFullCheckpoint, String startupRecoveryMessage,
            Supplier<Difficulty> serverDifficulty, String modVersion) {
        this(database, clock, callbacks, diagnostics, restoredFullCheckpoint, startupRecoveryMessage, serverDifficulty,
                modVersion, RulesConfig.defaults());
    }

    /**
     * A session on {@code baseRules} instead of the defaults: the seam for a test whose saved round runs on variant rules.
     * The seam ends here: the store and {@code FullCheckpoint} read every snapshot back onto the defaults, so such a
     * session cannot publish or restore a full checkpoint.
     */
    RoundSession(Path database, MonotonicClock clock, Executor callbacks,
            BiConsumer<String, Throwable> diagnostics, boolean restoredFullCheckpoint, String startupRecoveryMessage,
            Supplier<Difficulty> serverDifficulty, String modVersion, RulesConfig baseRules) {
        Objects.requireNonNull(database);
        this.baseRules = Objects.requireNonNull(baseRules);
        this.modVersion = Objects.requireNonNull(modVersion);
        this.serverDifficulty = Objects.requireNonNull(serverDifficulty);
        // The first round may be created on the IO thread; sample the server once on the owner thread.
        this.firstRoundDifficulty = serverDifficulty.get();
        this.database = database.toAbsolutePath().normalize();
        this.clock = Objects.requireNonNull(clock);
        this.callbacks = Objects.requireNonNull(callbacks);
        this.diagnostics = Objects.requireNonNull(diagnostics);
        this.restoredFullCheckpoint = restoredFullCheckpoint;
        this.startupRecoveryMessage = Objects.requireNonNull(startupRecoveryMessage);
        this.io = Executors.newSingleThreadExecutor(task -> {
            var thread = new Thread(task, "ror-round-sqlite");
            thread.setDaemon(true);
            return thread;
        });
        this.opening = supplyIo(() -> open(database));
        opening.whenComplete((loaded, error) -> callbacks.execute(() -> {
            if (stopping || state != State.OPENING) return;
            if (error != null) fail("轮次数据库打开失败", error);
            else install(loaded);
        }));
    }

    private static RulesConfig withDifficulty(RulesConfig rules, Difficulty difficulty) {
        return difficulty == null ? rules : rules.withDifficulty(difficulty);
    }

    private Loaded open(Path database) throws Exception {
        store = new SqliteRoundStore(database, modVersion);
        var latest = store.latest();
        RoundSnapshot snapshot;
        if (latest.isPresent()) {
            snapshot = RoundSnapshotCodec.decode(latest.get().payload(), baseRules);
            if (!snapshot.roundId().equals(latest.get().roundId()) || snapshot.version() != latest.get().version()) {
                throw new IllegalStateException("轮次快照与数据库标签不一致");
            }
        } else {
            snapshot = RoundEngine.create(UUID.randomUUID(), 1, ThreadLocalRandom.current().nextLong(),
                    withDifficulty(baseRules, firstRoundDifficulty), () -> 0).committed();
            requireCommitted(store.commit(new SnapshotWrite(snapshot.roundId(), -1, 0,
                    RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "ROUND_PREPARING")));
        }
        return new Loaded(snapshot, latest.isEmpty(), store.endEntrantCount(snapshot.roundId()));
    }

    private void install(Loaded loaded) {
        var stored = loaded.snapshot();
        engine = restoredFullCheckpoint ? RoundEngine.restoreVerifiedCheckpoint(stored, this::engineTime)
                : !startupRecoveryMessage.isEmpty() ? RoundEngine.restoreForRecovery(stored, this::engineTime) : loaded.fresh()
                ? RoundEngine.create(stored.roundId(), stored.sequence(), stored.seed(), stored.rules(), this::engineTime)
                : RoundEngine.restore(stored, this::engineTime);
        fullCheckpointResumePending = restoredFullCheckpoint;
        // A round resumed from its full checkpoint is not a fault: its note stays in the status and the timing is in
        // doubt, but TAB must not tell players something went wrong for the rest of the round.
        if (!restoredFullCheckpoint && !startupRecoveryMessage.isEmpty()) problem = startupRecoveryMessage;
        endEntrants = loaded.endEntrants();
        recoveringCountdown = !loaded.fresh() && stored.cleanShutdown() && stored.phase() == RoundPhase.COUNTDOWN
                && stored.participants().values().stream().anyMatch(player -> player.ready()
                        && player.role() == dev.rushorrot.core.round.ParticipantRole.LOBBY);
        restoredReady.clear();
        if (recoveringCountdown) stored.participants().values().stream()
                .filter(p -> p.ready() && p.role() == ParticipantRole.LOBBY).forEach(p -> restoredReady.add(p.id()));
        // An externally restored later phase needs the future world/profile
        // adapters. Keep its durable phase visible without progressing it.
        unsupportedPhase = engine.committed().phase() != RoundPhase.PREPARING;
        lastCheckpointNanos = clock.nanoTime();
        if (!loaded.fresh() && !unsupportedPhase && !stopping) {
            // A reopened clean checkpoint must become dirty before commands
            // open; a subsequent crash must never look like a clean stop.
            submit(engine.proposeCheckpoint(UUID.randomUUID(), false));
        } else {
            state = State.OPEN;
        }
    }

    public State state() { return state; }
    public String problem() { return problem; }
    public Optional<RoundSnapshot> snapshot() {
        return engine == null ? Optional.empty() : Optional.of(engine.committed());
    }
    public boolean mutationPending() { return pendingWrite != null || pendingRotationWrite != null || pendingAdminWrite != null || pendingRecoveryWrite != null; }
    /** Monster damage credit is buffered or queued and has not reached the committed round yet. */
    public boolean damageCreditPending() { return !damageCoins.isEmpty() || !queuedDamage.isEmpty(); }
    public Optional<RoundSnapshot> view() { return engine == null ? Optional.empty() : Optional.of(engine.view()); }
    public long endEntrants() { return endEntrants; }
    public void onRecordsChanged(Runnable listener) { recordsChanged = Objects.requireNonNull(listener); }

    /** Immediately closes new competitive actions, even while the terminal transaction is queued. */
    public boolean competitionLocked() {
        return fullCheckpointSaving || fullCheckpointResumePending || state != State.OPEN || engine == null || competitionEnding()
                || engine.committed().phase() != RoundPhase.RUNNING && engine.committed().phase() != RoundPhase.RESCUE;
    }

    /**
     * The part of {@link #competitionLocked} that only ends: the server stopping, an administrator's abort, or a result
     * being decided (the dragon's death, rescue time run out). Players are told the round is ending, not to retry.
     */
    public boolean competitionEnding() {
        return shutdownBoundary != null || adminBoundary != null || terminalCandidate != null
                || pendingTransition != null && pendingTransition.after().result() != null
                || engine != null && engine.rescueExpiredAt(clock.nanoTime());
    }

    public Optional<UUID> terminalBatchId() {
        return terminalCandidate == null ? Optional.empty() : Optional.of(terminalCandidate.batchId());
    }

    /**
     * Called only after the platform verifies the native first dragon and its irreversible death. {@code finisher} is the
     * killer's look at the blow, recorded with the terminal; {@code null} when not captured.
     */
    public void captureDragonDeath(CombatEvent event, UUID dragonId, dev.rushorrot.core.record.FinisherLook finisher) {
        Objects.requireNonNull(event); Objects.requireNonNull(dragonId);
        if (stopping || adminBoundary != null || shutdownBoundary != null || state != State.OPEN || !adaptersReady || terminalCandidate != null
                || !event.roundId().equals(engine.committed().roundId())
                || pendingTransition != null && pendingTransition.after().result() != null
                || engine.rescueExpiredAt(event.observedNanoTime())
                || engine.committed().result() != null || engine.committed().phase() != RoundPhase.RUNNING
                    && engine.committed().phase() != RoundPhase.RESCUE) return;
        // Validate before locking; source identity is frozen at attack creation, not checked against today's role.
        DragonDeathArbiter.adjudicate(engine.committed(), event, dragonId);
        terminalCandidate = event;
        firstDragonId = dragonId;
        terminalFinisher = finisher;
    }

    /**
     * Native AFTER_DEATH runs before hurtServer returns its immutable lethal evidence. killCredit is the
     * vanilla-style kill credit resolved at death; recentlyHurtByPlayer is the native getLastHurtByPlayer()
     * memory at death, naming someone other than the victim.
     */
    public void captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer) {
        captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer, Optional.empty());
    }

    /**
     * As above; {@code drop} names the revival totem the adapter prepared at this death, and where
     * ({@link RoundDeath#drop}). Returns whether the death was taken into a batch: a refused death drops nothing.
     * The batch may commit before this returns when it closes at once and the write completes on this thread.
     */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop) {
        return captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer,
                drop, Optional.empty());
    }

    /** As above; {@code trophy} is the dying human's head, given only if the engine credits a monster ({@link RoundDeath#trophy}). */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop,
            Optional<Trophy> trophy) {
        return captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer,
                drop, trophy, List.of());
    }

    /** As above; {@code assailants} is everyone recently remembered to have hurt the player ({@link RoundDeath#assailants}). */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop,
            Optional<Trophy> trophy, List<CombatOrigin> assailants) {
        Objects.requireNonNull(killCredit); Objects.requireNonNull(drop);
        Objects.requireNonNull(trophy); Objects.requireNonNull(assailants);
        if (engine == null || stopping || state != State.OPEN || !roundId.equals(engine.committed().roundId())
                || engine.committed().result() != null || terminalQueued) return false;
        var participant = engine.committed().participants().get(playerId);
        var identity = new DeathIdentity(lifeSequence, deploymentSequence);
        if (participant == null || participant.lifeSequence() != lifeSequence
                || participant.monsterDeploymentSequence() != deploymentSequence
                || participant.role() != ParticipantRole.HUMAN_ACTIVE && participant.role() != ParticipantRole.MONSTER_DEPLOYED
                || identity.equals(capturedDeaths.get(playerId))) return false;
        capturedDeaths.put(playerId, identity);
        UUID batch = batchId == null ? UUID.randomUUID() : batchId;
        var death = new RoundDeath(playerId, lifeSequence, deploymentSequence, Optional.empty(), killCredit, recentlyHurtByPlayer,
                drop, trophy, assailants);
        boolean taken = deathBatches.computeIfAbsent(batch, ignored -> new LinkedHashMap<>()).putIfAbsent(playerId, death) == null;
        if (batchId == null) finishDamageBatch(roundId, batch);
        return taken;
    }

    /**
     * An active human's revival totem is about to save it in place from a lethal hit (docs/plan/复生图腾掉落.md 2.5). The
     * world acts at once and the ledger follows, as for deaths: this decides synchronously whether the pop may happen
     * and, when it may, queues {@code TOTEM_SAVE} on the critical event queue. A death of the same body captured
     * afterwards (even in the same tick) closes into a batch that is queued behind it, so the charge is spent first.
     *
     * <p>True only when the save was queued: the session takes events (as {@link #enqueueAt} requires) within budget,
     * the competition is not locked, the player is the committed active human of {@code lifeSequence} and still has a
     * committed charge beyond the saves already in flight. The save then counts as in flight
     * ({@link #pendingTotemSaves}) until its event's commit callback, whether it commits, voids or fails.
     * {@code drop} names the revival totem the adapter prepared at the save, and where, registered unless the commit pays
     * it to a monster ({@code RoundEngine.proposeTotemSave}); it is {@linkplain #totemSaveDropInFlight in flight} for as long.
     */
    public boolean captureTotemSave(UUID roundId, UUID playerId, int lifeSequence, Optional<CombatOrigin> killCredit,
            Optional<TotemDropSpot> drop) {
        Objects.requireNonNull(roundId); Objects.requireNonNull(playerId); Objects.requireNonNull(killCredit);
        Objects.requireNonNull(drop);
        long now = clock.nanoTime();
        if (stopping || state != State.OPEN || !adaptersReady || adminBoundary != null
                || shutdownBoundary != null && now > shutdownBoundary || criticalQueued() >= EVENT_BUDGET
                || competitionLocked()) return false;
        var committed = engine.committed();
        var player = committed.participants().get(playerId);
        if (!committed.roundId().equals(roundId) || player == null || player.role() != ParticipantRole.HUMAN_ACTIVE
                || player.lifeSequence() != lifeSequence) return false;
        var key = new TotemSaveKey(playerId, lifeSequence);
        if (boundCharges(playerId, player) - totemSaves.getOrDefault(key, 0) < 1) return false;
        UUID eventId = UUID.randomUUID();
        // Counted before queueing: the event may apply and even commit inside enqueueAt.
        totemSaves.merge(key, 1, Integer::sum);
        totemSaveEvents.put(eventId, new TotemSaveEvent(key, drop.map(TotemDropSpot::token)));
        boolean queued = enqueueAt(now, e -> {
            try { return e.proposeTotemSave(eventId, roundId, playerId, lifeSequence, killCredit, drop); }
            catch (RuntimeException error) { releaseTotemSave(eventId); throw error; }
        });
        if (!queued) releaseTotemSave(eventId);
        return queued;
    }

    /** In-place revivals of the player's committed life already performed in the world but not yet committed. */
    public int pendingTotemSaves(UUID playerId) {
        if (engine == null || totemSaves.isEmpty()) return 0;
        var player = engine.committed().participants().get(playerId);
        return player == null ? 0 : totemSaves.getOrDefault(new TotemSaveKey(playerId, player.lifeSequence()), 0);
    }

    /** The player's committed revival charges not already spent by a save in flight: what the held stack shows. */
    public int totemChargesLeft(UUID playerId) {
        var player = engine == null ? null : engine.committed().participants().get(playerId);
        return player == null ? 0 : Math.max(0, boundCharges(playerId, player) - pendingTotemSaves(playerId));
    }

    /**
     * The committed balance, lowered by a write still in flight that lowers it: an administrator's take that has not
     * committed yet already binds, so a save cannot spend a totem whose removal is being written and then void for free.
     * A save's own write is left out: {@link #totemSaves} already counts it.
     */
    private int boundCharges(UUID playerId, Participant committed) {
        var pending = pendingTransition;
        var after = pending == null || totemSaveEvents.containsKey(pending.eventId()) ? null
                : pending.after().participants().get(playerId);
        return after == null ? committed.revivalCharges() : Math.min(committed.revivalCharges(), after.revivalCharges());
    }

    /**
     * Whether {@code token} is the drop of a save whose event has not reached its commit callback: until then the engine
     * may still register it. Released before the committed listener runs, so a listener sees either the registration
     * or a drop that will never be registered.
     */
    public boolean totemSaveDropInFlight(UUID token) {
        Objects.requireNonNull(token);
        return totemSaveEvents.values().stream().anyMatch(event -> event.drop().filter(token::equals).isPresent());
    }

    private void releaseTotemSave(UUID eventId) {
        var event = totemSaveEvents.remove(eventId);
        if (event != null) totemSaves.computeIfPresent(event.key(), (ignored, count) -> count > 1 ? count - 1 : null);
    }

    private void clearTotemSaves() { totemSaves.clear(); totemSaveEvents.clear(); }

    public void captureLethalEvidence(CombatEvent event) {
        if (!event.lethal()) return;
        var deaths = deathBatches.get(event.batchId());
        var death = deaths == null ? null : deaths.get(event.victimId());
        if (death != null) deaths.put(event.victimId(), death.withCause(event));
    }

    /** Milli-health a deployed monster's attack brought on a human of this round, before armour (§6.1). */
    public void recordMonsterDamage(UUID roundId, UUID owner, int life, int sortie, UUID victim, long damageMilli) {
        recordMonsterDamage(roundId, owner, life, sortie, victim, damageMilli, false);
    }

    /**
     * As {@link #recordMonsterDamage(UUID, UUID, int, int, UUID, long)}; {@code gatherHit} when the hit was an arrow
     * from the monster's own bow, one hit the skeleton's gathering may count (docs/plan/骷髅专武.md §5.2). Whether the
     * monster has gathering is the wallet's to decide.
     */
    public void recordMonsterDamage(UUID roundId, UUID owner, int life, int sortie, UUID victim, long damageMilli, boolean gatherHit) {
        if (damageMilli <= 0 || engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId)) return;
        var view = engine.view();
        int weight = Bounty.permille(view.rules(),
                Bounty.standing(view.rules(), view.participants(), victim).stars());
        var run = new DamageRun(roundId, owner, life, sortie, victim);
        var open = openRuns.get(run);
        var key = open != null && open.bountyPermille() == weight ? open
                : new DamageKey(roundId, owner, life, sortie, victim, weight, nextRun++);
        openRuns.put(run, key);
        damageCoins.merge(key, new DamageTally(damageMilli, gatherHit ? 1 : 0), DamageTally::plus);
    }

    private void flushDamageCoins(boolean force) {
        long now = clock.nanoTime();
        if (damageCoins.isEmpty() || !force && now - lastDamageFlushNanos < DAMAGE_FLUSH_NANOS) return;
        flushDamageCoinsAt(now);
    }

    /**
     * Queued events run on their own timestamp, and the engine's projection is monotonic. A flush
     * that precedes another event must therefore use that event's time, never a later one.
     */
    private void flushDamageCoinsAt(long time) {
        if (damageCoins.isEmpty()) return;
        lastDamageFlushNanos = Math.max(lastDamageFlushNanos, time);
        var byRound = new LinkedHashMap<UUID, List<RoundEngine.DamageCoins>>();
        damageCoins.forEach((key, tally) -> byRound.computeIfAbsent(key.round(), ignored -> new java.util.ArrayList<>())
                .add(key.coins(tally)));
        damageCoins.clear(); openRuns.clear();
        byRound.forEach((round, entries) -> {
            var queued = new RoundEngine.QueuedDamageCoins(time, round, entries);
            queuedDamage.add(queued);
            if (!enqueueAt(time, e -> {
                queuedDamage.remove(queued);
                return e.proposeMonsterDamageCoins(UUID.randomUUID(), round, entries);
            })) queuedDamage.remove(queued);
        });
    }

    /**
     * Worth, in milli-levels, of a deployed monster's body now, including damage this session has not
     * committed. The pending transition, each queued credit event at its own event time and the
     * per-hit buffer at the current time are replayed exactly as the formal credit will run them, so
     * a bounty tier crossed while a write is in flight weighs each batch the way it will be paid.
     */
    public java.util.OptionalInt monsterWorth(UUID playerId) {
        if (engine == null) return java.util.OptionalInt.empty();
        var body = engine.committed().participants().get(playerId);
        if (body == null || body.role() != ParticipantRole.MONSTER_DEPLOYED) return java.util.OptionalInt.empty();
        var roundId = engine.committed().roundId();
        var queued = new java.util.ArrayList<RoundEngine.QueuedDamageCoins>();
        for (var batch : queuedDamage) {
            var own = batch.entries().stream().filter(entry -> entry.owner().equals(playerId)).toList();
            if (!own.isEmpty()) queued.add(new RoundEngine.QueuedDamageCoins(batch.time(), batch.roundId(), own));
        }
        var buffered = new java.util.ArrayList<RoundEngine.DamageCoins>();
        damageCoins.forEach((key, tally) -> {
            if (key.round().equals(roundId) && key.owner().equals(playerId)) buffered.add(key.coins(tally));
        });
        // A death batch flushes the buffer on the current clock; a recall or death already pending
        // still settles the same sortie's credit.
        var projected = engine.projectDamageCoins(queued, roundId, buffered, clock.nanoTime());
        var owner = projected.participants().get(playerId);
        if (owner == null
                || owner.lifeSequence() != body.lifeSequence()
                || owner.monsterDeploymentSequence() != body.monsterDeploymentSequence()) return java.util.OptionalInt.empty();
        return java.util.OptionalInt.of(dev.rushorrot.core.round.MonsterWorth.milliLevels(projected.rules(), owner.wallet()));
    }

    /** All victims, rewards and self-death commit once, before rescue or completion is published. */
    public void finishDamageBatch(UUID roundId, UUID batchId) {
        if (engine == null || !engine.committed().roundId().equals(roundId)) return;
        boolean completes = terminalCandidate != null && !terminalQueued
                && terminalCandidate.roundId().equals(roundId) && terminalCandidate.batchId().equals(batchId);
        var deaths = deathBatches.remove(batchId);
        if (!completes && (deaths == null || deaths.isEmpty())) return;
        if (completes) terminalQueued = true;
        var terminal = completes ? terminalCandidate : null;
        var dragon = firstDragonId;
        var victims = deaths == null ? List.<RoundDeath>of() : List.copyOf(deaths.values());
        long time = completes ? terminal.observedNanoTime() : clock.nanoTime();
        // Damage dealt before these deaths is credited first, on the batch's own timestamp: the
        // first dragon's batch replays the earlier observed time and must not follow a later event.
        flushDamageCoinsAt(time);
        enqueueAt(time, e -> e.proposeDeathBatch(UUID.randomUUID(), roundId, victims,
                terminal == null ? null : DragonDeathArbiter.adjudicate(e.committed(), terminal, dragon)));
    }

    /** A verified adapter calls this only after players, recordings and all world handles have been released. */
    public void rotationReady(UUID oldRoundId) {
        if (stopping || state != State.OPEN || mutationPending() || !events.isEmpty()
                || !engine.committed().roundId().equals(oldRoundId)
                || engine.committed().phase() != RoundPhase.ROTATING) return;
        var next = RoundEngine.create(UUID.randomUUID(), Math.addExact(engine.committed().sequence(), 1),
                ThreadLocalRandom.current().nextLong(), withDifficulty(baseRules, serverDifficulty.get()), this::engineTime).committed();
        pendingNextRound = next;
        adaptersReady = false;
        unsupportedPhase = true;
        var write = supplyIo(() -> store.commit(new SnapshotWrite(next.roundId(), -1, 0,
                RoundSnapshotCodec.encode(next), UUID.randomUUID(), "ROUND_PREPARING")));
        pendingRotationWrite = write;
        write.whenComplete((result, error) -> callbacks.execute(() -> {
            if (stopping || pendingRotationWrite != write || pendingNextRound != next) return;
            pendingRotationWrite = null;
            pendingNextRound = null;
            if (error != null || result == CommitResult.STALE) {
                fail("下轮创建提交失败", error != null ? error : new IllegalStateException("轮次版本已过期"));
                return;
            }
            installNextRound(next);
        }));
    }

    private void installNextRound(RoundSnapshot next) {
        var before = engine.committed();
        engine = RoundEngine.create(next.roundId(), next.sequence(), next.seed(), next.rules(), this::engineTime);
        terminalCandidate = null;
        firstDragonId = null;
        terminalFinisher = null;
        terminalQueued = false;
        deathBatches.clear();
        capturedDeaths.clear();
        clearTotemSaves();
        adminBoundary = null;
        endPortalProposals.clear();
        endEntrants = 0;
        adaptersReady = false;
        unsupportedPhase = false;
        recoveringCountdown = false;
        startupRecoveryMessage = "";
        // Only a startup note can still stand here (a fault stops rotation): it belonged to the round just left.
        problem = "";
        fullCheckpointResumePending = false;
        lastCheckpointNanos = clock.nanoTime();
        if (!stopping) try { committedListener.accept(before, next); }
        catch (RuntimeException failure) { fail("新轮已持久化但适配器应用失败", failure); }
    }

    /** The durable event type while the commit listener runs; empty otherwise. */
    public String committedEventType() { return committedEventType; }

    /** While the commit listener runs for an End portal entry ({@code RoundEngine.END_PORTAL_ENTRY}): whose, and which portal. */
    public Optional<EndPortalEntered> committedEndPortalEntry() { return Optional.ofNullable(committedEndPortalEntry); }

    public void onCommitted(BiConsumer<RoundSnapshot, RoundSnapshot> listener) {
        committedListener = Objects.requireNonNull(listener);
    }

    /** Only called by verified world/profile adapters, never an operator command. */
    public void adaptersReady(UUID roundId) {
        if (state != State.OPEN || mutationPending() || engine == null
                || !engine.committed().roundId().equals(roundId)) return;
        var phase = engine.committed().phase();
        if (phase == RoundPhase.RECOVERY_REQUIRED) return;
        adaptersReady = true;
        unsupportedPhase = false;
        if (phase == RoundPhase.PREPARING) submit(engine.proposeWorldReady(UUID.randomUUID()));
        else if (engine.committed().cleanShutdown() || fullCheckpointResumePending) {
            submit(engine.proposeCheckpoint(UUID.randomUUID(), false), reply -> {
                if (reply.success()) fullCheckpointResumePending = false;
            }, "完整保存点续局已持久化。");
        }
    }

    /** Called on the server thread only; no transition or callback can be in flight. */
    public boolean canSaveFullCheckpoint() {
        return state == State.OPEN && !stopping && adaptersReady && !unsupportedPhase && !competitionLocked()
                && !mutationPending() && events.isEmpty() && evidencePending == 0 && progressPending == 0 && queriesPending == 0
                && deathBatches.isEmpty() && engine.committed().phase() == RoundPhase.RUNNING;
    }

    public boolean beginFullCheckpoint() {
        if (!canSaveFullCheckpoint()) return false;
        fullCheckpointStartedNanos = clock.nanoTime();
        fullCheckpointCaptured = false;
        fullCheckpointSaving = true;
        return true;
    }

    public RoundSnapshot exportFullCheckpoint(Path target) throws Exception {
        var export = exportFullCheckpointAsync(target);
        export.written().get(15, TimeUnit.SECONDS);
        return export.snapshot();
    }

    /** The committed checkpoint snapshot and its SQLite image, which is still being written. */
    public record CheckpointExport(RoundSnapshot snapshot, CompletableFuture<Void> written) {}

    /**
     * Commits the checkpoint marker and queues the SQLite image without waiting for it. The single IO
     * thread runs the export before any later write, so the image is exactly this committed state.
     */
    public CheckpointExport exportFullCheckpointAsync(Path target) throws Exception {
        if (!fullCheckpointSaving) throw new IllegalStateException("Full checkpoint barrier is not held");
        var transition = engine.proposeCheckpoint(UUID.randomUUID(), false);
        try {
            var result = supplyIo(() -> commitTransition(transition)).get(15, TimeUnit.SECONDS);
            complete(transition, result, null);
            if (state != State.OPEN) throw new IllegalStateException(problem);
            fullCheckpointCaptured = true;
        } catch (Exception error) {
            if (engine.pending()) { engine.reject(transition, "完整保存点状态提交失败"); fail("完整保存点状态提交失败", error); }
            throw error;
        }
        CompletableFuture<Void> written = supplyIo(() -> { store.exportCheckpoint(target); return null; });
        return new CheckpointExport(engine.committed(), written);
    }

    /** True only inside the periodic checkpoint barrier, which locks competition for at most one blocking save. */
    public boolean savingFullCheckpoint() { return fullCheckpointSaving; }

    public void endFullCheckpoint() {
        fullCheckpointSaving = false;
        if (state == State.OPEN && engine != null && !engine.pending()) {
            if (fullCheckpointCaptured) engine.resumeAfterCheckpoint();
            else engine.excludeFailedCheckpointPause(clock.nanoTime() - fullCheckpointStartedNanos);
        }
        lastCheckpointNanos = clock.nanoTime();
    }

    public String startupRecoveryMessage() {
        if (!startupRecoveryMessage.isEmpty()) return startupRecoveryMessage;
        return engine != null && engine.committed().phase() == RoundPhase.RECOVERY_REQUIRED
                ? "服务器异常退出，当前没有可用于自动续局的完整保存点；已保留对局和档案，请等待管理员处理。" : "";
    }

    public void adapterFailure(String reason, Throwable error) { fail(reason, error); }

    public void recordEvidence(EvidenceWrite evidence) {
        // A committed result closes the round's evidence record; celebration fights are never stored.
        if (stopping || state != State.OPEN || !engine.committed().roundId().equals(evidence.roundId())
                || engine.committed().result() != null) return;
        if (evidencePending >= 256) { fail("战斗证据队列超出预算", new IllegalStateException("暂停比赛，保留证据")); return; }
        evidencePending++;
        supplyIo(() -> store.recordEvidence(evidence)).whenComplete((result, error) -> {
            if (error != null) evidenceFailure = error;
            callbacks.execute(() -> {
                if (stopping) return;
                evidencePending--;
                if (error != null) fail("战斗证据保存失败", error);
            });
        });
    }

    /** The native collector calls this at observation time, before any later FINISH can enter the IO queue. */
    public void recordProgress(ProgressWrite progress) {
        if (competitionLocked() || stopping || !adaptersReady || !engine.committed().roundId().equals(progress.roundId())) return;
        var participant = engine.committed().participants().get(progress.playerId());
        if (participant == null || !participant.online() || !participant.role().isActiveHuman()) return;
        if (progressPending >= 256) { fail("统计记录队列超出预算", new IllegalStateException("暂停比赛并保留档案")); return; }
        progressPending++;
        supplyIo(() -> {
            requireCommitted(store.recordProgress(progress));
            return store.endEntrantCount(progress.roundId());
        }).whenComplete((count, error) -> {
            if (error != null) evidenceFailure = error;
            callbacks.execute(() -> {
                progressPending--;
                if (stopping) return;
                if (error != null) fail("参赛统计保存失败", error);
                else if (engine.committed().roundId().equals(progress.roundId())) {
                    boolean changed = endEntrants != count;
                    endEntrants = count;
                    if (changed) recordsChanged.run();
                }
            });
        });
    }

    /*
     * Record queries count one season. Without a season they count the season in play: the one the current round
     * belongs to. A season started while a round is under way takes effect with the next round (its first sequence),
     * so until then the boards, titles and careers stay those of the season the round began in.
     */

    /** A page of the season in play's settled rounds, newest first, voided ones included. */
    public CompletableFuture<List<RoundHistory>> history(int limit, int offset) {
        long playing = playingSequence();
        return query(() -> store.history(seasonInPlay(playing), limit, offset));
    }
    /** A page of {@code season}'s settled rounds, newest first, voided ones included. */
    public CompletableFuture<List<RoundHistory>> history(int season, int limit, int offset) {
        return query(() -> store.history(season, limit, offset));
    }
    public CompletableFuture<Optional<RoundHistory>> history(UUID roundId) {
        return query(() -> store.roundHistory(roundId));
    }
    public CompletableFuture<Optional<RoundHistory>> historyBySequence(long sequence) {
        return query(() -> store.historyBySequence(sequence));
    }
    public CompletableFuture<Optional<RoundHistory>> latestHistoryBefore(long sequence) {
        return query(() -> store.latestHistoryBefore(sequence));
    }
    /** Everything {@code roundId}'s report shows {@code reader}, as one query; empty while the round is not settled. */
    public CompletableFuture<Optional<dev.rushorrot.core.book.ReportFacts>> report(UUID roundId, UUID reader) {
        return query(() -> store.reportFacts(roundId, reader));
    }
    /** A page of the season in play's fastest-clear board. */
    public CompletableFuture<List<LeaderboardEntry>> leaderboard(int limit, int offset) {
        long playing = playingSequence();
        return query(() -> store.leaderboard(seasonInPlay(playing), limit, offset));
    }
    /** A page of {@code season}'s fastest-clear board, as it stands (a past season's is final). */
    public CompletableFuture<List<LeaderboardEntry>> leaderboard(int season, int limit, int offset) {
        return query(() -> store.leaderboard(season, limit, offset));
    }
    /** The reigning champion with the head of the fastest-clear board, read together as one query. */
    public record Honours(Optional<Champion> champion, List<LeaderboardEntry> fastest) {
        public Honours { Objects.requireNonNull(champion); fastest = List.copyOf(fastest); }
    }
    public CompletableFuture<Honours> honours(int fastest) {
        long playing = playingSequence();
        return query(() -> {
            int season = seasonInPlay(playing);
            return new Honours(store.champion(season), store.leaderboard(season, fastest, 0));
        });
    }
    /** The season in play's reigning champion with the look they won in, read together for the camp's podium. */
    public CompletableFuture<Optional<dev.rushorrot.core.record.ChampionStand>> championStand() {
        long playing = playingSequence();
        return query(() -> {
            var champion = store.champion(seasonInPlay(playing));
            if (champion.isEmpty()) return Optional.<dev.rushorrot.core.record.ChampionStand>empty();
            var crowned = champion.orElseThrow();
            return Optional.of(new dev.rushorrot.core.record.ChampionStand(crowned, store.finisherLook(crowned.round().roundId())));
        });
    }
    /** The season in play's winners, reigning champion and fastest-clear record holders, read together as one query. */
    public CompletableFuture<dev.rushorrot.core.record.HonourRoll> honourRoll() {
        long playing = playingSequence();
        return query(() -> store.honourRoll(seasonInPlay(playing)));
    }
    /**
     * What a settled round's clear did to its season's and its winner's records, against the earlier rounds of its own
     * season; NONE before it settles, and for a voided round.
     */
    public CompletableFuture<dev.rushorrot.core.record.RecordBreak> recordBreak(UUID roundId) {
        return query(() -> store.recordBreak(roundId));
    }
    /** Whether the camp has played {@code player}'s crown ceremony for {@code roundId}. */
    public CompletableFuture<Boolean> crownCeremonyPlayed(UUID roundId, UUID player) {
        return query(() -> store.crownCeremonyPlayed(roundId, player));
    }
    /**
     * Records the crown ceremony just played. Not durable evidence: a lost write only means the ceremony plays once more
     * after a restart, so a failure never stops the session.
     */
    public CompletableFuture<Boolean> recordCrownCeremony(UUID roundId, UUID player) {
        return query(() -> store.recordCrownCeremony(roundId, player));
    }
    /** The season in play's settled rounds, newest first, each with its established winner's record. */
    public CompletableFuture<List<RoundListing>> roundListings(int limit, int offset) {
        long playing = playingSequence();
        return query(() -> store.roundListings(seasonInPlay(playing), limit, offset));
    }
    /** {@code season}'s settled rounds, newest first, each with its established winner's record. */
    public CompletableFuture<List<RoundListing>> roundListings(int season, int limit, int offset) {
        return query(() -> store.roundListings(season, limit, offset));
    }
    public CompletableFuture<Optional<RoundCard>> roundCard(UUID roundId) {
        return query(() -> store.roundCard(roundId));
    }
    /** One player's record over the season in play; empty when they have not taken part in it. */
    public CompletableFuture<Optional<Career>> career(UUID playerId) {
        long playing = playingSequence();
        return query(() -> store.career(seasonInPlay(playing), playerId));
    }
    /**
     * One player's record over the season in play, with that season's name when there has been more than one season
     * (empty while there has only been the first, which needs no name).
     */
    public record SeasonCareer(Optional<String> season, Optional<Career> career) {
        public SeasonCareer { Objects.requireNonNull(season); Objects.requireNonNull(career); }
    }
    public CompletableFuture<SeasonCareer> seasonCareer(UUID playerId) {
        long playing = playingSequence();
        return query(() -> {
            var seasons = store.seasons();
            var season = dev.rushorrot.core.record.Season.of(seasons, playing);
            return new SeasonCareer(seasons.size() > 1 ? Optional.of(season.title()) : Optional.empty(),
                    store.career(season.number(), playerId));
        });
    }
    /** One player's record over {@code season}; empty when they did not take part in it. */
    public CompletableFuture<Optional<Career>> career(int season, UUID playerId) {
        return query(() -> store.career(season, playerId));
    }
    /** Every season by number, the first included. */
    public CompletableFuture<List<dev.rushorrot.core.record.Season>> seasons() {
        return query(() -> store.seasons());
    }
    /**
     * The latest season started. While a round that began before it is still under way, this is already the new season,
     * though the season in play (which the record queries count by default) is still the round's own; see
     * {@link #seasonInPlay()}.
     */
    public CompletableFuture<dev.rushorrot.core.record.Season> currentSeason() {
        return query(() -> store.currentSeason());
    }
    /** The season the current round belongs to: the one the record queries count when not given a season. */
    public CompletableFuture<dev.rushorrot.core.record.Season> seasonInPlay() {
        long playing = playingSequence();
        return query(() -> store.seasonOf(playing));
    }
    /** The seasons before the season in play, latest first: the ones that have ended. */
    public CompletableFuture<List<dev.rushorrot.core.record.Season>> pastSeasons() {
        long playing = playingSequence();
        return query(() -> {
            int now = seasonInPlay(playing);
            return store.seasons().stream().filter(season -> season.number() < now).toList().reversed();
        });
    }
    /** The sequence of the round in play; with none, a sequence every season starts before, so the latest season. */
    private long playingSequence() { return engine == null ? Long.MAX_VALUE : engine.committed().sequence(); }
    /** On the IO thread: the number of the season {@code playing} belongs to. */
    private int seasonInPlay(long playing) throws java.sql.SQLException { return store.seasonOf(playing).number(); }
    /** A page of a settled round's participants, with the round itself; empty when the round is not settled. */
    public record Roster(RoundHistory round, List<ParticipantRecord> participants) {
        public Roster { Objects.requireNonNull(round); participants = List.copyOf(participants); }
    }
    /**
     * One settled round of the season in play for the camp's archive, found by {@code seek}, with every participant and
     * the finisher's look, read in one read transaction; empty when no settled round of the season answers the seek, so
     * paging ends at the season's edges. A round after a sequence is the nearest settled one, stepping over sequences
     * that never settled.
     */
    public CompletableFuture<Optional<dev.rushorrot.core.record.ArchiveRound>> archiveRound(dev.rushorrot.core.lobby.ArchivePages.Seek seek) {
        Objects.requireNonNull(seek);
        long sequence = seek.sequence(), playing = playingSequence();
        return query(() -> {
            int season = seasonInPlay(playing);
            return switch (seek.kind()) {
                case LATEST -> store.latestArchiveRound(season);
                case AT -> store.archiveRoundAt(season, sequence);
                case BEFORE -> store.archiveRoundBefore(season, sequence);
                case AFTER -> store.archiveRoundAfter(season, sequence);
            };
        });
    }
    public CompletableFuture<Optional<Roster>> roster(UUID roundId, int limit, int offset) {
        return query(() -> {
            var round = store.roundHistory(roundId);
            return round.isEmpty() ? Optional.<Roster>empty()
                    : Optional.of(new Roster(round.get(), store.participantRecords(roundId, limit, offset)));
        });
    }
    public CompletableFuture<List<ParticipantRecord>> participants(UUID roundId, int limit, int offset) {
        return query(() -> store.participantRecords(roundId, limit, offset));
    }
    public CompletableFuture<Optional<ParticipantRecord>> participant(UUID roundId, UUID playerId) {
        return query(() -> store.participantRecord(roundId, playerId));
    }
    public CompletableFuture<Long> participantCount(UUID roundId) { return query(() -> store.participantCount(roundId)); }
    public CompletableFuture<List<AdminAudit>> audits(UUID roundId, int limit, int offset) {
        return query(() -> store.audits(roundId, limit, offset));
    }
    /** Commits any revision, a void or its undoing included; the store refuses one its constraints do not allow. */
    public void reviseHistory(HistoryRevision revision, AdminAudit audit, Consumer<Reply> reply) {
        var sequence = new java.util.concurrent.atomic.AtomicLong();
        adminIo(() -> {
            sequence.set(store.roundHistory(revision.roundId()).map(RoundHistory::sequence).orElse(0L));
            return store.reviseHistory(revision, audit);
        }, reply, () -> switch (revision.action()) {
            case VOID -> "第 " + sequence.get() + " 轮成绩已作废：这一轮不再计入最快榜、冠军和荣誉，参赛记录照常保留。";
            case UNVOID -> "第 " + sequence.get() + " 轮成绩已恢复，重新计入最快榜、冠军和荣誉。";
            case CORRECT, VERIFY -> "成绩修订与审计已持久化；营地里的玩家会收到新版战报，替换旧版。";
        }, () -> recordsChanged.run());
    }

    /**
     * Starts the next season at round {@code firstSequence}, with its audit. The caller picks the first round: the current
     * one while it has not begun, otherwise the next. Refused when that round is not after the current season's first,
     * or when a round from it on has already settled.
     */
    public void startSeason(long firstSequence, AdminAudit audit, Consumer<Reply> reply) {
        Objects.requireNonNull(audit);
        var started = new java.util.concurrent.atomic.AtomicReference<dev.rushorrot.core.record.Season>();
        adminIo(() -> {
            var result = store.startSeason(firstSequence, audit);
            started.set(store.seasonOf(firstSequence));
            return result;
        }, reply, () -> "第 " + started.get().number() + " 赛季已开始，从第 " + firstSequence + " 轮起计入新赛季。",
                () -> recordsChanged.run());
    }

    /** Persist a retry intent before touching external world tasks; never clears a failed session. */
    public void auditWorldRetry(AdminAudit audit, Runnable retry, Consumer<Reply> reply) {
        if (engine == null || !engine.committed().roundId().equals(audit.roundId())
                || engine.committed().phase() != RoundPhase.PREPARING) {
            reply.accept(new Reply(false, "仅允许重试当前 PREPARING 轮次的世界准备。")); return;
        }
        adminIo(() -> store.recordAdminAudit(audit), reply,
                "世界重试请求已审计；继续按原轮次、原种子准备，完成后才允许加入。", retry);
    }

    private void adminIo(IoAction<CommitResult> action, Consumer<Reply> reply, String success, Runnable applied) {
        adminIo(action, reply, () -> success, applied);
    }

    /** {@code success} is read on the server thread once the write has applied. */
    private void adminIo(IoAction<CommitResult> action, Consumer<Reply> reply, Supplier<String> success, Runnable applied) {
        if (state != State.OPEN || stopping || shutdownBoundary != null) { reply.accept(new Reply(false, status())); return; }
        if (mutationPending() || !events.isEmpty()) { reply.accept(new Reply(false, "上一项状态仍在提交，请稍后重试。")); return; }
        var write = supplyIo(action);
        pendingAdminWrite = write;
        write.whenComplete((result, error) -> {
            boolean invalidRequest = rootCause(error) instanceof IllegalArgumentException;
            if (error != null && !invalidRequest) evidenceFailure = error;
            callbacks.execute(() -> {
                if (stopping || pendingAdminWrite != write) return;
                pendingAdminWrite = null;
                if (state != State.OPEN) { reply.accept(new Reply(false, problem)); return; }
                if (error != null) {
                    if (invalidRequest) {
                        reply.accept(new Reply(false, "管理请求不符合原始证据或修订约束：" + rootCause(error).getMessage()));
                        drainEvent(); return;
                    }
                    fail("管理写入失败", error); reply.accept(new Reply(false, problem)); return;
                }
                if (result == CommitResult.STALE) {
                    reply.accept(new Reply(false, "管理目标已改变，请重新查看后执行命令。")); return;
                }
                try { applied.run(); reply.accept(new Reply(true, success.get())); }
                catch (RuntimeException failed) {
                    // The durable intent remains available even if the external adapter refuses the retry.
                    reply.accept(new Reply(false, "请求已审计，但适配器未执行：" + failed.getMessage()));
                    diagnostics.accept("管理适配器请求失败", failed);
                }
                drainEvent();
            });
        });
    }

    public void adminStart(String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false, () -> engine.proposeAdminStart(UUID.randomUUID()), reply,
                "管理员开赛已持久化；只带已就绪的玩家出发。");
    }

    public void adminAbort(String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, true, () -> engine.proposeAbort(UUID.randomUUID(), reason), reply,
                "本轮已中止并保存原因与审计；立即回大厅，安全释放旧世界后轮换。");
    }

    /** Trusted server API shared by commands and future automatic rules; actor identifies its source. */
    public void requestParticipationExit(UUID roundId, UUID playerId, ParticipantRole expectedRole,
            int expectedLife, int expectedDeployment, ParticipantRole destination,
            String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeParticipationExit(UUID.randomUUID(), roundId, playerId, expectedRole,
                        expectedLife, expectedDeployment, destination), reply,
                destination == ParticipantRole.DISQUALIFIED ? "本轮参赛资格已取消；下轮恢复资格。"
                        : "已退出本轮；本轮不能重新参赛，下轮恢复资格。",
                destination == ParticipantRole.DISQUALIFIED ? "DISQUALIFY" : "WITHDRAW",
                r -> adminValue(r) + ",player=" + playerId + ",identity=" + r.participants().get(playerId));
    }

    /** Seal input during the durable exit, before the old competition profile is suspended. */
    public boolean participationExitReserved(UUID playerId) {
        if (pendingTransition == null) return false;
        var after = pendingTransition.after().participants().get(playerId);
        var before = pendingTransition.before().participants().get(playerId);
        return before != null && after != null && before.role() != after.role() && after.role().isExcluded();
    }

    /** Gives ({@code delta > 0}) or takes back revival charges; see docs/plan/管理员命令与面板.md. */
    public void adminRevival(UUID roundId, UUID playerId, int lifeSequence, int expectedCharges,
            int delta, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminRevival(UUID.randomUUID(), roundId, playerId, lifeSequence, expectedCharges, delta),
                reply, (delta > 0 ? "已发放 " + delta : "已收回 " + -delta) + " 个复生图腾，剩余 " + ((long) expectedCharges + delta)
                        + " 个；本轮成绩标记待核验。", "REVIVAL_ADJUST", r -> adminValue(r) + participantValue(r, playerId));
    }

    public void adminCoins(UUID roundId, UUID playerId, int lifeSequence, int expectedCoins,
            int delta, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminCoins(UUID.randomUUID(), roundId, playerId, lifeSequence, expectedCoins, delta),
                reply, (delta > 0 ? "已发放 " + delta : "已收回 " + -delta) + " 枚怪物币，现有 " + ((long) expectedCoins + delta)
                        + " 枚；本轮成绩标记待核验。", "COINS_ADJUST", r -> adminValue(r) + participantValue(r, playerId));
    }

    public void adminDeployCooldown(UUID roundId, UUID playerId, int lifeSequence, long cooldownNanos,
            String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminDeployCooldown(UUID.randomUUID(), roundId, playerId, lifeSequence, cooldownNanos),
                reply, (cooldownNanos == 0 ? "出击冷却已清零" : "出击冷却已设为 " + cooldownNanos / 1_000_000_000L + " 秒")
                        + "；本轮成绩标记待核验。", "DEPLOY_COOLDOWN", r -> adminValue(r) + participantValue(r, playerId));
    }

    /** {@code human} null lifts every lock the monster holds. */
    public void adminHuntUnlock(UUID roundId, UUID playerId, UUID human, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminHuntUnlock(UUID.randomUUID(), roundId, playerId, human),
                reply, "击败锁定已清除；本轮成绩标记待核验。", "HUNT_UNLOCK", r -> adminValue(r) + participantValue(r, playerId));
    }

    public void adminEndShelter(UUID roundId, UUID playerId, int lifeSequence, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminEndShelter(UUID.randomUUID(), roundId, playerId, lifeSequence),
                reply, "初入荒野已结束；本轮成绩标记待核验。", "SHELTER_END", r -> adminValue(r) + participantValue(r, playerId));
    }

    /** Locks an active human's bounty at {@code stars} for this life, or lifts the lock with {@link HumanThreat#UNLOCKED}. */
    public void adminBountyLock(UUID roundId, UUID playerId, int lifeSequence, int stars, String actor, String reason,
            Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminBountyLock(UUID.randomUUID(), roundId, playerId, lifeSequence, stars),
                reply, (stars == HumanThreat.UNLOCKED ? "悬赏锁定已解除" : "悬赏已锁定为 " + Bounty.starText(stars))
                        + "；本轮成绩标记待核验。", "BOUNTY_LOCK", r -> adminValue(r) + participantValue(r, playerId));
    }

    public void adminPhaseTimer(UUID roundId, long remainingNanos, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminPhaseTimer(UUID.randomUUID(), roundId, remainingNanos),
                reply, "当前阶段剩余时间已设为 " + remainingNanos / 1_000_000_000L + " 秒。", "PHASE_TIMER",
                r -> adminValue(r) + ",remainingNanos=" + r.remainingPhaseNanos());
    }

    public void adminPause(UUID roundId, boolean paused, String actor, String reason, Consumer<Reply> reply) {
        requestAdminTransition(actor, reason, false,
                () -> engine.proposeAdminPause(UUID.randomUUID(), roundId, paused),
                reply, paused ? "比赛已暂停，计时已冻结；本轮成绩标记待核验。" : "比赛已继续。", paused ? "PAUSE" : "RESUME",
                r -> adminValue(r) + ",adminPaused=" + r.adminPaused());
    }

    private static String participantValue(RoundSnapshot round, UUID playerId) {
        var p = round.participants().get(playerId);
        if (p == null) return ",player=" + playerId;
        return ",player=" + playerId + ",role=" + p.role() + ",life=" + p.lifeSequence() + ",revivalCharges=" + p.revivalCharges()
                + ",coins=" + p.wallet().coins() + ",deployCooldownNanos=" + p.monsterCooldownNanos()
                + ",huntLocks=" + p.huntLocks().size() + ",shelterWaived=" + p.shelterWaived()
                + ",bountyStars=" + Bounty.stars(round.rules(), p) + ",bountyLock=" + p.threat().forLife(p.lifeSequence()).lockedStars();
    }

    /** This only restores database availability. Native effects and competition remain quarantined. */
    public void recheckStorage(String actor, String reason, Consumer<Reply> reply) {
        if (state != State.FAILED || stopping || shutdownBoundary != null || engine == null) {
            reply.accept(new Reply(false, "仅支持已有轮次的 FAILED 数据库重新核验；启动失败需保留资料并重启处理。")); return;
        }
        if (mutationPending() || evidencePending != 0 || progressPending != 0 || queriesPending != 0) {
            reply.accept(new Reply(false, "已受理的 IO 或回调尚未排空，请稍后重新申请。")); return;
        }
        try { validateAdminMetadata(actor, reason); }
        catch (IllegalArgumentException error) { reply.accept(new Reply(false, error.getMessage())); return; }
        var previous = engine.committed();
        String previousProblem = problem;
        state = State.RECHECKING;
        var write = supplyIo(() -> {
            // Never turn a missing/replaced database into a new empty bootstrap database.
            if (!java.nio.file.Files.isRegularFile(database, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new java.io.IOException("原数据库缺失或不是普通文件，拒绝重新建库");
            }
            if (store != null) { store.close(); store = null; }
            store = new SqliteRoundStore(database, modVersion);
            store.checkIntegrity();
            var data = store.latest().orElseThrow(() -> new IllegalStateException("原数据库没有轮次快照"));
            var durable = RoundSnapshotCodec.decode(data.payload(), baseRules);
            if (!data.roundId().equals(durable.roundId()) || data.version() != durable.version()
                    || !durable.roundId().equals(previous.roundId()) || durable.version() < previous.version()
                    || durable.sequence() != previous.sequence() || durable.seed() != previous.seed()
                    || !durable.rules().equals(previous.rules())) {
                throw new IllegalStateException("数据库最新轮次与故障目标不符，拒绝替换或回退原轮次");
            }
            store.roundHistory(durable.roundId()); // Verify the immutable terminal and any audited projections.
            var recovered = RoundEngine.restoreForRecovery(durable, () -> 0);
            var transition = recovered.proposeCheckpoint(UUID.randomUUID(), false);
            var after = transition.after();
            var audit = new AdminAudit(transition.eventId(), after.roundId(), actor, "RECHECK_STORAGE", reason,
                    adminValue(durable) + ";failure=" + dev.rushorrot.core.book.SafeBookText.literal(previousProblem, 4096),
                    adminValue(after), System.currentTimeMillis());
            requireCommitted(store.commitAdmin(new SnapshotWrite(after.roundId(), durable.version(), after.version(),
                    RoundSnapshotCodec.encode(after), transition.eventId(), "RECOVERY_RECHECK"), audit));
            return new Loaded(after, false, store.endEntrantCount(after.roundId()));
        });
        pendingRecoveryWrite = write;
        write.whenComplete((loaded, error) -> callbacks.execute(() -> {
            if (stopping || pendingRecoveryWrite != write) return;
            pendingRecoveryWrite = null;
            if (error != null) {
                fail("存储重新核验失败，继续隔离", error); reply.accept(new Reply(false, problem)); return;
            }
            installRecovery(loaded);
            reply.accept(new Reply(true, dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                    ? "数据库已重新核验并持久化审计；本轮无法续局，服务器将自动作废并开始新一轮。"
                    : "数据库已重新核验并持久化审计；仍为 RECOVERY_REQUIRED，全员留厅。世界／档案故障仍需单独修复。"));
        }));
    }

    private void installRecovery(Loaded loaded) {
        var dropped = takeQueuedRequests();
        engine = RoundEngine.restoreForRecovery(loaded.snapshot(), this::engineTime);
        endEntrants = loaded.endEntrants();
        events.clear(); queuedOnce.clear(); queuedConnections.clear(); queuedDamage.clear(); damageCoins.clear(); openRuns.clear();
        // Their events went with the queue: none of them will commit.
        arrowsInFlight.clear();
        deathBatches.clear(); capturedDeaths.clear(); endPortalProposals.clear();
        clearTotemSaves();
        terminalCandidate = null; firstDragonId = null; terminalFinisher = null; terminalQueued = false;
        evidenceFailure = null; failureBoundary = null; adminBoundary = null;
        recoveringCountdown = false; adaptersReady = false; unsupportedPhase = true;
        lastCheckpointNanos = clock.nanoTime();
        problem = "";
        state = State.OPEN;
        // Answered last, once the reloaded round stands: a reply may already ask it something.
        refuse(dropped, Reply.refused(Refusal.SUSPENDED, "轮次已从存档重新载入，排队的请求未执行。"));
    }

    public boolean canRetryRecovery() {
        return !stopping && shutdownBoundary == null && engine != null
                && (state == State.FAILED || state == State.OPEN && engine.committed().phase() == RoundPhase.RECOVERY_REQUIRED)
                && !mutationPending() && evidencePending == 0 && progressPending == 0 && queriesPending == 0;
    }

    /** Keep this session object and its adapter bindings; only the worker's database handle is replaced. */
    public void suspendForOnlineRecovery() throws Exception {
        if (!canRetryRecovery()) throw new IllegalStateException("当前不是可重试的故障轮，或已受理的写入尚未排空");
        state = State.RECHECKING;
        supplyIo(() -> { if (store != null) { store.close(); store = null; } return null; }).get(15, TimeUnit.SECONDS);
    }

    public void reloadOnlineCheckpoint(RoundSnapshot expected, String actor, long savedAt) throws Exception {
        if (state != State.RECHECKING) throw new IllegalStateException("在线恢复未持有数据库屏障");
        Loaded loaded = supplyIo(() -> open(database)).get(15, TimeUnit.SECONDS);
        if (!loaded.snapshot().equals(expected)) throw new IllegalStateException("恢复后的数据库与已确认保存点不一致");
        installRecovery(loaded);
        engine = RoundEngine.restoreVerifiedCheckpoint(loaded.snapshot(), this::engineTime);
        online.clear(); restoredReady.clear();
        fullCheckpointResumePending = true;
        startupRecoveryMessage = "管理员已恢复到保存点 " + java.time.Instant.ofEpochMilli(savedAt) + "；成绩待核验";
        var transition = engine.proposeCheckpoint(UUID.randomUUID(), false);
        var audit = new AdminAudit(transition.eventId(), expected.roundId(), actor, "RECOVER_CHECKPOINT",
                "管理员确认在线续局", "故障轮；恢复到=" + java.time.Instant.ofEpochMilli(savedAt),
                adminValue(transition.after()), System.currentTimeMillis());
        var result = supplyIo(() -> store.commitAdmin(new SnapshotWrite(expected.roundId(), expected.version(),
                transition.after().version(), RoundSnapshotCodec.encode(transition.after()), transition.eventId(), "RECOVER_CHECKPOINT"), audit))
                .get(15, TimeUnit.SECONDS);
        requireCommitted(result);
        if (!engine.accept(transition)) throw new IllegalStateException("在线续局提交失效");
    }

    /** Used after a failed attempt so another point can be offered without unlocking gameplay. */
    public void onlineRecoveryFailed(Throwable error) {
        fullCheckpointResumePending = false;
        fail("无法自动恢复，继续保留故障隔离", error);
    }

    public void closeRecovery(String actor, String reason, Consumer<Reply> reply) {
        closeRecovery(actor, reason, "CLOSE_RECOVERY", () -> engine.proposeCloseRecovery(UUID.randomUUID(), reason), reply);
    }

    /** Audit actor of {@link #voidUnresumable}: the server itself, never a person. */
    public static final String AUTOMATIC_ACTOR = "server:auto-recovery";

    /**
     * {@link #closeRecovery} without waiting for anybody: a quarantined round can no longer be resumed automatically,
     * so it is voided at once and the next round follows; the history can still be voided or corrected afterwards.
     */
    public void voidUnresumable(Consumer<Reply> reply) {
        closeRecovery(AUTOMATIC_ACTOR, "服务器故障后本轮无法自动续局，自动作废并开始新轮", "AUTO_VOID_RECOVERY",
                () -> engine.proposeVoidUnresumable(UUID.randomUUID()), reply);
    }

    /** Whether {@link #voidUnresumable} would be accepted now: a quarantined round, with no write still under way. */
    public boolean unresumableVoidable() { return state == State.OPEN && canRetryRecovery(); }

    private void closeRecovery(String actor, String reason, String action, java.util.function.Supplier<RoundTransition> proposal,
            Consumer<Reply> reply) {
        if (state != State.OPEN || stopping || shutdownBoundary != null || engine == null
                || engine.committed().phase() != RoundPhase.RECOVERY_REQUIRED) {
            reply.accept(new Reply(false, "仅允许结束当前 RECOVERY_REQUIRED 轮次；FAILED 需先重新核验存储。")); return;
        }
        if (mutationPending() || evidencePending != 0 || progressPending != 0 || queriesPending != 0) {
            reply.accept(new Reply(false, "已受理的 IO 尚未排空，请稍后重试。")); return;
        }
        try {
            validateAdminMetadata(actor, reason);
            var transition = proposal.get();
            var audit = new AdminAudit(transition.eventId(), transition.after().roundId(), actor, action, reason,
                    adminValue(transition.before()), adminValue(transition.after()), System.currentTimeMillis());
            submit(transition, audit, result -> {
                if (result.success()) { unsupportedPhase = false; recordsChanged.run(); }
                reply.accept(result);
            }, "恢复轮次结束决策与审计已持久化；原终局／资格记录保留，待档案、录像与世界安全释放后才创建下轮。");
        } catch (IllegalStateException | IllegalArgumentException error) { reply.accept(new Reply(false, error.getMessage())); }
    }

    private static void validateAdminMetadata(String actor, String reason) {
        dev.rushorrot.core.admin.AdminText.text(actor, 256);
        dev.rushorrot.core.admin.AdminText.reason(reason);
        if (actor.length() > 256) throw new IllegalArgumentException("操作者标识超过审计字段长度。");
    }

    private void requestAdminTransition(String actor, String reason, boolean abort,
            java.util.function.Supplier<RoundTransition> proposal, Consumer<Reply> reply, String success) {
        requestAdminTransition(actor, reason, abort, proposal, reply, success, abort ? "ABORT" : "START",
                RoundSession::adminValue);
    }

    private void requestAdminTransition(String actor, String reason, boolean abort,
            java.util.function.Supplier<RoundTransition> proposal, Consumer<Reply> reply, String success,
            String action, java.util.function.Function<RoundSnapshot, String> values) {
        if (fullCheckpointSaving || state != State.OPEN || stopping || shutdownBoundary != null || terminalCandidate != null) {
            reply.accept(new Reply(false, "轮次已冻结或状态不可写，不能执行管理转换。")); return;
        }
        if (!adaptersReady) { reply.accept(blockedParticipation()); return; }
        if (abort && engine.committed().phase() == RoundPhase.PREPARING) {
            reply.accept(new Reply(false, "世界准备阶段保留原轮重试；本批只中止已就绪的轮次。")); return;
        }
        if (mutationPending() || !events.isEmpty()) { reply.accept(Reply.refused(Refusal.BUSY, "上一项状态仍在提交，请稍后重试。")); return; }
        long accepted = clock.nanoTime();
        eventTime = accepted;
        try {
            dev.rushorrot.core.admin.AdminText.text(actor, 256);
            dev.rushorrot.core.admin.AdminText.reason(reason);
            if (actor.length() > 256) throw new IllegalArgumentException("操作者标识超过审计字段长度。");
            var transition = proposal.get();
            var audit = new AdminAudit(transition.eventId(), transition.after().roundId(), actor,
                    action, reason, values.apply(transition.before()), values.apply(transition.after()),
                    System.currentTimeMillis());
            if (abort) adminBoundary = accepted;
            submit(transition, audit, reply, success);
        } catch (IllegalStateException | IllegalArgumentException error) { reply.accept(new Reply(false, error.getMessage())); }
        finally { eventTime = Long.MIN_VALUE; }
    }

    private static String adminValue(RoundSnapshot round) {
        return "round=" + round.roundId() + ",version=" + round.version() + ",phase=" + round.phase()
                + ",challengeNanos=" + round.challengeNanos() + ",uncertain=" + round.timingUncertain()
                + ",result=" + round.result();
    }
    /** The automatic report claim of {@code roundId}'s {@code edition} for {@code player}; empty once that edition is stale. */
    public CompletableFuture<Optional<BookClaim>> ensureBook(UUID player, UUID roundId, int edition) {
        return durableBook(() -> store.ensureAutomaticBookClaim(player, roundId, edition));
    }
    public CompletableFuture<Boolean> markBookDelivered(UUID player, UUID roundId, int edition) {
        return durableBook(() -> store.markBookDelivered(player, roundId, edition));
    }

    private <T> CompletableFuture<T> durableBook(IoAction<T> action) {
        return query(action, true);
    }

    /** Bounded async reads; public futures are completed on the server callback executor. */
    private <T> CompletableFuture<T> query(IoAction<T> action) {
        return query(action, false);
    }
    private <T> CompletableFuture<T> query(IoAction<T> action, boolean durable) {
        if (fullCheckpointSaving && durable) return CompletableFuture.failedFuture(new IllegalStateException("正在保存完整对局"));
        if (stopping || state != State.OPEN) return CompletableFuture.failedFuture(new IllegalStateException(status()));
        if (queriesPending >= 32) return CompletableFuture.failedFuture(new IllegalStateException("历史查询繁忙，请稍后重试。"));
        queriesPending++;
        var delivered = new CompletableFuture<T>();
        supplyIo(action).whenComplete((value, error) -> {
            // The shutdown barrier sees failed durable IO without requiring a main-thread callback.
            if (durable && error != null) evidenceFailure = error;
            callbacks.execute(() -> {
            queriesPending--;
            if (stopping) delivered.completeExceptionally(new IllegalStateException("服务器正在停止。"));
            else if (error != null) {
                if (durable) fail("历史书待领状态保存失败", error);
                delivered.completeExceptionally(error);
            }
            else delivered.complete(value);
            });
        });
        return delivered;
    }

    public String status() {
        if (state == State.OPENING) return "比赛模式正在打开轮次数据库，请稍后查询。";
        if (state == State.RECHECKING) return "正在重新核验原数据库并写入恢复审计；比赛继续隔离。";
        if (state == State.FAILED) return "比赛模式已停止状态变更：" + problem
                + (engine == null ? "" : "轮次 " + engine.committed().roundId() + "，版本 " + engine.committed().version()
                    + (dev.rushorrot.RushOrRotProperties.recoveryAutoVoid()
                        ? "。服务器每 15 秒自动核验存储一次，通过后作废本轮并开始新一轮；也可由权限等级 3 的管理员申请 /ror admin recheck-storage <原因>。"
                        : "。存储修复后，权限等级 3 的管理员可申请 /ror admin recheck-storage <原因>；核验后仍留厅隔离。"));
        if (state == State.CLOSED) return "比赛模式已停止。";
        var round = engine.committed();
        return "轮次 " + round.sequence() + "（" + round.roundId() + "），阶段 " + round.phase()
                + "，已持久化版本 " + round.version()
                + "。" + (mutationPending() ? "正在提交状态。" : "")
                + (startupRecoveryMessage().isEmpty() ? "" : startupRecoveryMessage() + "。")
                + (round.phase() == RoundPhase.RECOVERY_REQUIRED
                    ? "恢复隔离中；全员留在大厅。权限等级 4 的管理员可用 /ror admin recovery 检查并确认在线续局，或用 /ror admin close-recovery 放弃故障轮并开始新轮。" : "")
                + (recoveringCountdown ? "正常重启倒计时已暂挂，等待原已就绪玩家完成档案核验。" : "")
                + (adaptersReady ? "有效挑战 " + engine.view().challengeMillis() + " ms，在线活人 "
                    + engine.view().onlineHumans() + "，暂停原因 " + engine.view().pauseReason() + "。"
                    : unsupportedPhase ? "已保留原阶段；正在核对世界与档案。" : ADAPTERS_PENDING)
                + (round.result() == null ? "" : "结算 " + round.result().kind() + "，胜者 "
                    + (round.result().winner() == null ? "待核验" : round.participants().get(round.result().winner()).name()
                        + "（" + round.result().winner() + "）")
                    + "，阶段剩余 " + engine.view().remainingPhaseMillis() + " ms。");
    }

    private java.util.function.Predicate<UUID> assemblyGuard;
    private java.util.Set<UUID> stopAssemblyEligible;
    private final java.util.Set<UUID> restoredReady = new java.util.HashSet<>();
    public void assemblyGuard(java.util.function.Predicate<UUID> guard) { assemblyGuard = Objects.requireNonNull(guard); }

    /**
     * Drop tokens of the committed round's loose totems someone is near right now (within
     * {@code TotemExpiry.attendRadius}), asked once a second for the tick; an expired totem with someone near does not
     * yet return to the witch. The platform installs {@code TotemDrops.attended}; without it nobody is ever near.
     */
    private java.util.function.Function<RoundSnapshot, java.util.Set<UUID>> totemAttendance = round -> java.util.Set.of();
    public void totemAttendance(java.util.function.Function<RoundSnapshot, java.util.Set<UUID>> attendance) {
        totemAttendance = Objects.requireNonNull(attendance);
    }

    /**
     * The participants of the committed round whose bodies stand in its End now, asked once a second for the tick
     * (末地传送门公布); the round counts the online active humans among them. The platform installs
     * {@code EndPortalEntries.inEnd}, which leaves out entrants whose entry has yet to reach {@link #endPortalEntered};
     * without it the End is always empty.
     */
    private java.util.function.Function<RoundSnapshot, java.util.Set<UUID>> endPresence = round -> java.util.Set.of();
    public void endPresence(java.util.function.Function<RoundSnapshot, java.util.Set<UUID>> presence) {
        endPresence = Objects.requireNonNull(presence);
    }
    /**
     * Per-player reservation begins only after the final native position proof has been accepted: from the moment the
     * entry is requested (it may wait in {@link #events} behind other writes) until it commits or is refused.
     */
    public boolean admissionReserved(UUID id) {
        for (var event : events) if (event instanceof PlayerRequest request && id.equals(request.admits())) return true;
        if (pendingTransition == null) return false;
        var after = pendingTransition.after().participants().get(id);
        var before = pendingTransition.before().participants().get(id);
        return after != null && after.role() == ParticipantRole.HUMAN_ACTIVE && (before == null || before.role() == ParticipantRole.LOBBY);
    }
    public boolean recoveringCountdown() { return recoveringCountdown; }
    public boolean originalReady(UUID roundId, UUID id) {
        var round = snapshot().orElse(null);
        return restoredReady.contains(id) && round != null && round.phase() == RoundPhase.COUNTDOWN && round.roundId().equals(roundId)
                && round.participants().containsKey(id) && round.participants().get(id).ready()
                && round.participants().get(id).role() == ParticipantRole.LOBBY;
    }
    /**
     * Guard and round tag are checked at acceptance; late completion is reconciled before any start. {@code skin} is the
     * player's skin as it registers, recorded with the round, {@code null} when unknown.
     */
    public void requestAssembly(UUID roundId, UUID playerId, String name, PlayerSkin skin, boolean ready, Consumer<Reply> reply) {
        if (ready && assemblyGuard != null && !assemblyGuard.test(playerId)) {
            reply.accept(new Reply(false, "请在档案核验完成后主动站入集结区。")); return;
        }
        requestAction(() -> {
            // It may have waited in the queue: a player who left the circle meanwhile is not made ready.
            if (ready && assemblyGuard != null && !assemblyGuard.test(playerId))
                throw new Refusal.Exception(Refusal.LEFT_ASSEMBLY, "登记期间已离开集结区，本次准备已失效。");
            return engine.proposeAssembly(UUID.randomUUID(), roundId, playerId, name, skin, ready);
        }, result ->
                reply.accept(result.success() && ready && assemblyGuard != null && !assemblyGuard.test(playerId)
                        ? Reply.refused(Refusal.LEFT_ASSEMBLY, "登记期间已离开集结区，本次准备已失效。") : result),
                ready ? "已准备，离开集结区可取消。" : "已取消准备。");
    }
    /** Only the native adapter can prove a saved UUID has verified and safely regained its circle position. */
    public void restoreReady(UUID roundId, UUID playerId, String name, boolean safe, Consumer<Reply> reply) {
        if (!originalReady(roundId, playerId) || state != State.OPEN || stopping || !adaptersReady
                || shutdownBoundary != null || mutationPending() || !events.isEmpty()) {
            reply.accept(new Reply(false, "上次集结仍在恢复。")); return;
        }
        if (safe && assemblyGuard != null && !assemblyGuard.test(playerId)) {
            reply.accept(new Reply(false, "恢复站位尚未核验。")); return;
        }
        online.put(playerId, name);
        var transition = engine.proposeRestoredReady(UUID.randomUUID(), roundId, playerId, name, safe);
        submit(transition, result -> {
            if (result.success() && engine.committed().roundId().equals(roundId)) {
                restoredReady.remove(playerId);
                if (safe) recoveringCountdown = false;
            }
            reply.accept(result);
        }, safe ? "恢复上次准备，离区取消。" : "原集结落点不安全，已取消准备并放到圈外。");
    }

    /**
     * A mid-round entry; timing starts once the landing is confirmed online. {@code skin} is the player's skin as it joins,
     * recorded with the round; {@code null} when unknown.
     */
    public void requestJoin(UUID playerId, String name, PlayerSkin skin, Consumer<Reply> reply) {
        requestAction(playerId, () -> engine.proposeAdmissionJoin(UUID.randomUUID(), playerId, name, skin), reply, "已加入本轮。");
    }

    public void requestRevival(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            Consumer<Reply> reply) {
        requestAction(() -> engine.proposeRevival(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence), reply, "复生资格已消费，正在降落到远离出生点的荒野。");
    }

    public void requestShopPurchase(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            dev.rushorrot.core.round.ShopOffer offer, int price, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeShopPurchase(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, offer, price), reply, "已购买" + offer.title() + "。");
    }

    /** The witch's revival totem trade (issue #110); never a {@link dev.rushorrot.core.round.ShopOffer}. */
    public void requestTotemTrade(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeTotemTrade(UUID.randomUUID(), roundId, playerId, lifeSequence, deploymentSequence),
                reply, "已从女巫处换得复生图腾。");
    }

    public void requestWitchGuideSeen(UUID roundId, UUID playerId, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeWitchGuideSeen(UUID.randomUUID(), roundId, playerId), reply, "女巫的碎碎念已读。");
    }

    public void requestRevivalSupplyLanded(UUID roundId, UUID playerId, int lifeSequence, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeRevivalSupplyLanded(UUID.randomUUID(), roundId, playerId, lifeSequence), reply,
                "复生补给已送达。");
    }

    public void requestMonsterCoinDrop(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            int count, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, count), reply, "怪物币已丢出。");
    }

    public void requestMonsterCoinPickup(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            int count, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeMonsterCoinPickup(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, count), reply, "怪物币已拾取。");
    }

    public void requestTrophyDrop(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            UUID trophyId, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeTrophyDrop(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, trophyId), reply, "头颅已丢出。");
    }

    public void requestTrophyPickup(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            Trophy trophy, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeTrophyPickup(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, trophy), reply, "头颅已拾取。");
    }

    /**
     * A human, or a monster out on sortie {@code deploymentSequence}, takes the registered floor totem {@code token};
     * refused (busy, frozen, taken, its own) like any action.
     */
    public void requestLooseTotemPickup(UUID roundId, UUID token, UUID playerId, int lifeSequence, int deploymentSequence,
            Consumer<Reply> reply) {
        requestAction(() -> engine.proposeLooseTotemPickup(UUID.randomUUID(), roundId, token, playerId, lifeSequence,
                deploymentSequence),
                reply, "复生图腾已拾取。");
    }

    /**
     * The floor totem {@code token} now lies at {@code place} (the void returned it, water carried it, ...). Queued
     * fire-and-forget like a milestone, once per token and place: a totem no longer registered there by the time the
     * event applies (taken, returned, its round over, already moved) settles as a plain checkpoint. An unregistered token,
     * or a frozen competition, is ignored; {@code TotemDrops}' patrol asks again every second until the registration
     * reads the place.
     */
    public void looseTotemMoved(UUID roundId, UUID token, dev.rushorrot.core.round.TotemPlace place) {
        var key = "move/" + token + "/" + place;
        if (engine == null || stopping || state != State.OPEN || competitionLocked() || queuedOnce.contains(key)
                || !engine.committed().roundId().equals(roundId) || !movable(projected(), roundId, token, place)) return;
        enqueueOnce(key, e -> movable(e.committed(), roundId, token, place)
                ? e.proposeLooseTotemMoved(UUID.randomUUID(), roundId, token, place)
                : e.proposeCheckpoint(UUID.randomUUID(), false));
    }

    private static boolean movable(RoundSnapshot round, UUID roundId, UUID token, dev.rushorrot.core.round.TotemPlace place) {
        return round.roundId().equals(roundId)
                && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE && round.remainingPhaseNanos() > 0)
                && round.looseTotem(token).filter(totem -> !totem.place().equals(place)).isPresent();
    }

    public void requestVaultOpen(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            dev.rushorrot.core.round.ShopOffer key, dev.rushorrot.core.round.MonsterWallet.GearSlot slot,
            java.util.Set<MonsterRole> roles, String item, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeVaultOpen(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, key, slot, roles, item), reply, "宝库已开启。");
    }

    public void requestGearMove(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, int serial,
            dev.rushorrot.core.round.MonsterWallet.GearMove move, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeGearMove(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, serial, move), reply, switch (move) {
                    case WEAR -> "已穿上这件装备。";
                    case UNWEAR -> "已脱下这件装备。";
                    case STORE -> "已存入寄存柜。";
                    case RETRIEVE -> "已从寄存柜取出。";
                });
    }

    public void requestMonsterRole(UUID round, UUID player, int life, int sortie, MonsterRole role, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeMonsterRole(UUID.randomUUID(), round, player, life, sortie, role),
                reply, "怪物角色已保存；维度由追猎目标决定。");
    }

    /** Pays the creeper booth to charge this camp creeper's unlocked ticket at {@code expectedPrice}. */
    public void requestCreeperCharge(UUID round, UUID player, int life, int sortie, int expectedPrice, Consumer<Reply> reply) {
        requestAction(() -> engine.proposeCreeperCharge(UUID.randomUUID(), round, player, life, sortie, expectedPrice),
                reply, "苦力怕已带电。");
    }

    /**
     * Lightning struck a deployed paid creeper. Queued fire-and-forget like a milestone: a creeper whose ticket is no
     * longer plain, or whose sortie has moved on, by the time the event applies settles as a plain checkpoint.
     */
    public void creeperStruck(UUID roundId, UUID playerId, int life, int sortie) {
        var key = "strike/" + playerId + "/" + life + "/" + sortie;
        if (engine == null || stopping || state != State.OPEN || competitionLocked() || queuedOnce.contains(key)
                || !engine.committed().roundId().equals(roundId) || !chargeable(projected(), roundId, playerId, life, sortie)) return;
        enqueueOnce(key, e -> chargeable(e.committed(), roundId, playerId, life, sortie)
                ? e.proposeCreeperStruck(UUID.randomUUID(), roundId, playerId, life, sortie)
                : e.proposeCheckpoint(UUID.randomUUID(), false));
    }

    private static boolean chargeable(RoundSnapshot round, UUID roundId, UUID playerId, int life, int sortie) {
        var player = round.participants().get(playerId);
        return round.roundId().equals(roundId)
                && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE)
                && player != null && player.role() == ParticipantRole.MONSTER_DEPLOYED && player.online()
                && player.monsterRole() == MonsterRole.CREEPER
                && player.lifeSequence() == life && player.monsterDeploymentSequence() == sortie
                && player.wallet().creeperTicket() == dev.rushorrot.core.round.CreeperTicket.PLAIN;
    }

    public void requestPersonalHunt(dev.rushorrot.core.hunt.PersonalHuntRequest request, int sortie, Consumer<Reply> reply) {
        requestAction(() -> engine.proposePersonalHunt(UUID.randomUUID(), request, sortie), reply, "个人追猎出场身份已保存。");
    }

    public void requestMonsterReturn(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            Consumer<Reply> reply) {
        requestMonsterReturn(roundId, playerId, lifeSequence, deploymentSequence, "", reply);
    }

    /** A non-empty {@code parkedBody} pauses the sortie instead of ending it. */
    public void requestMonsterReturn(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            String parkedBody, Consumer<Reply> reply) {
        long seconds = snapshot().map(r -> (RoundEngine.returnCooldownNanos(r.rules()) + 999_999_999L) / 1_000_000_000L).orElse(0L);
        String wait = seconds == 0 ? "随时可以再次追猎。" : seconds + " 秒后可以再次追猎。";
        requestAction(() -> engine.proposeMonsterReturn(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence, parkedBody), reply,
                parkedBody.isEmpty() ? "已返回怪物营地；" + wait : "已返回怪物营地，本次出场已暂存；" + wait);
    }

    /** Internal platform compensation; no player command may invoke this cooldown refund. */
    public void requestMonsterDeployCancelled(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence,
            Consumer<Reply> reply) {
        requestAction(() -> engine.proposeMonsterDeployCancelled(UUID.randomUUID(), roundId, playerId,
                lifeSequence, deploymentSequence), reply, "出场安全重验未通过，已回到大厅且保留出场机会。");
    }

    /**
     * The platform put a personal hunt's body down at its drop point. Queued like a death rather than requested like an
     * action: it must commit before any later disconnect of the same body, which would otherwise find the sortie still
     * landing and cancel it, refunding goods the landed body already holds.
     */
    public void monsterLanded(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence) {
        if (engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId)) return;
        enqueue(e -> {
            var current = e.committed();
            var player = current.participants().get(playerId);
            if (!current.roundId().equals(roundId) || current.phase() != RoundPhase.RUNNING && current.phase() != RoundPhase.RESCUE
                    || player == null || player.role() != ParticipantRole.MONSTER_DEPLOYED || !player.online()
                    || player.lifeSequence() != lifeSequence || player.monsterDeploymentSequence() != deploymentSequence
                    || !player.sortie().landing()) {
                return e.proposeCheckpoint(UUID.randomUUID(), false);
            }
            return e.proposeMonsterLanded(UUID.randomUUID(), roundId, playerId, lifeSequence, deploymentSequence,
                    System.currentTimeMillis());
        });
    }

    /**
     * A reserve-arrow event queued for the engine and not yet committed: a spend, or the move onto the quarry's new
     * stars, by sortie {@code deploymentSequence} of life {@code lifeSequence} at {@code atEpochMillis}.
     */
    private record ArrowInFlight(UUID roundId, int lifeSequence, int deploymentSequence, boolean spend, long atEpochMillis) {}
    /**
     * Per player, its reserve-arrow events in the order they were queued, each dropped once committed (or refused into
     * a checkpoint); {@link #installRecovery} drops them with the queue they were in.
     */
    private final Map<UUID, ArrayDeque<ArrowInFlight>> arrowsInFlight = new java.util.HashMap<>();

    /**
     * {@code playerId}'s reserve arrows (备箭) as the engine will find them: the committed stock, then each event still
     * queued for it applied as the engine applies it, at its own moment, against the quarry's stars in the committed
     * round ({@link Sortie.Reserve#spend(int, long)}, {@link Sortie.Reserve#restar}). Empty for a body that stocks none.
     * Read it with {@link Sortie.Reserve#at(int, long)} and those same stars.
     */
    public Optional<Sortie.Reserve> arrowReserve(UUID playerId) {
        if (engine == null) return Optional.empty();
        var round = engine.committed();
        var player = round.participants().get(playerId);
        if (player == null || player.role() != ParticipantRole.MONSTER_DEPLOYED || player.arrowReserve().isEmpty()) return Optional.empty();
        int stars = HuntPressure.quarryStars(round, playerId);
        var view = player.arrowReserve().get();
        var queued = arrowsInFlight.get(playerId);
        if (queued != null) for (var event : queued) {
            if (!event.roundId().equals(round.roundId()) || event.lifeSequence() != player.lifeSequence()
                    || event.deploymentSequence() != player.monsterDeploymentSequence()) continue;
            view = event.spend() ? view.spend(stars, event.atEpochMillis()).orElse(view) : view.restar(stars, event.atEpochMillis());
        }
        return Optional.of(view);
    }

    /**
     * A skeleton out on sortie {@code deploymentSequence} loosed one reserve arrow (备箭) at {@code nowEpochMillis}. The
     * arrow is already in flight: a click must loose at once, so the spend is queued like a landing instead of requested
     * like an action (which a write still in flight would refuse), and the engine checks it against the stock when it
     * applies. One the engine refuses (a stock the platform misread, a body that left in between) commits a checkpoint
     * instead. Until committed it counts in {@link #arrowReserve}. Returns whether the spend was taken; false when the
     * queue refused it.
     */
    public boolean arrowSpent(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, long nowEpochMillis) {
        if (engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId)) return false;
        return queueArrowEvent(new ArrowInFlight(roundId, lifeSequence, deploymentSequence, true, nowEpochMillis), playerId,
                e -> e.proposeArrowSpent(UUID.randomUUID(), roundId, playerId, lifeSequence, deploymentSequence, nowEpochMillis));
    }

    /**
     * The skeleton's quarry changed stars, seen at {@code nowEpochMillis}: its reserve arrows move onto the new table
     * from that moment ({@link RoundEngine#proposeArrowRestar}). Queued only while {@link #arrowReserve}, the queued
     * events counted, is on other stars than the quarry's, so a caller may ask every tick.
     */
    public void arrowRestar(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, long nowEpochMillis) {
        if (engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId)) return;
        var round = engine.committed();
        var player = round.participants().get(playerId);
        var reserve = arrowReserve(playerId).orElse(null);
        if (reserve == null || player.lifeSequence() != lifeSequence || player.monsterDeploymentSequence() != deploymentSequence
                || reserve.stars() == HuntPressure.tier(HuntPressure.quarryStars(round, playerId))) return;
        queueArrowEvent(new ArrowInFlight(roundId, lifeSequence, deploymentSequence, false, nowEpochMillis), playerId,
                e -> e.proposeArrowRestar(UUID.randomUUID(), roundId, playerId, lifeSequence, deploymentSequence, nowEpochMillis));
    }

    /** Queues a reserve-arrow event and counts it in flight until it is committed. */
    private boolean queueArrowEvent(ArrowInFlight event, UUID playerId, Function<RoundEngine, RoundTransition> propose) {
        // Counted before it is queued: the queue may apply it, and its write may complete, within this call.
        var queued = arrowsInFlight.computeIfAbsent(playerId, ignored -> new ArrayDeque<>());
        queued.addLast(event);
        boolean taken = enqueueAt(clock.nanoTime(), e -> arrowEvent(e, event.roundId(), playerId, event.lifeSequence(),
                event.deploymentSequence(), () -> propose.apply(e)), ignored -> dropArrowInFlight(playerId, event));
        if (!taken) dropArrowInFlight(playerId, event);
        return taken;
    }

    private void dropArrowInFlight(UUID playerId, ArrowInFlight event) {
        var queued = arrowsInFlight.get(playerId);
        if (queued == null) return;
        queued.removeFirstOccurrence(event);
        if (queued.isEmpty()) arrowsInFlight.remove(playerId);
    }

    /** A queued reserve-arrow event never fails the session: one that no longer applies commits a checkpoint. */
    private static RoundTransition arrowEvent(RoundEngine e, UUID roundId, UUID playerId, int lifeSequence,
            int deploymentSequence, java.util.function.Supplier<RoundTransition> event) {
        var current = e.committed();
        var player = current.participants().get(playerId);
        if (current.roundId().equals(roundId) && player != null && player.role() == ParticipantRole.MONSTER_DEPLOYED
                && player.lifeSequence() == lifeSequence && player.monsterDeploymentSequence() == deploymentSequence) {
            // Refused (no arrow to hand, stars already moved, the sortie not landed): nothing to record.
            try { return event.get(); }
            catch (IllegalStateException | IllegalArgumentException stale) {}
        }
        return e.proposeCheckpoint(UUID.randomUUID(), false);
    }

    public void monsterDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence) {
        if (engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId)) return;
        enqueue(e -> {
            var current = e.committed();
            var player = current.participants().get(playerId);
            // Queued duplicate deaths or callbacks from an earlier outing cannot reset a new outing.
            if (!current.roundId().equals(roundId) || current.phase() != RoundPhase.RUNNING
                    || player == null || player.role() != ParticipantRole.MONSTER_DEPLOYED || !player.online()
                    || player.lifeSequence() != lifeSequence || player.monsterDeploymentSequence() != deploymentSequence) {
                return e.proposeCheckpoint(UUID.randomUUID(), false);
            }
            return e.proposeMonsterDeath(UUID.randomUUID(), roundId, playerId, lifeSequence, deploymentSequence);
        });
    }

    /**
     * A human life completed a native advancement. Only scored milestones not yet counted for that life are
     * queued; anything that changed before the event applies settles as a plain checkpoint.
     */
    public void threatMilestone(UUID roundId, UUID playerId, int lifeSequence, String advancement) {
        var key = "milestone/" + playerId + "/" + lifeSequence + "/" + advancement;
        if (engine == null || stopping || state != State.OPEN || competitionLocked() || queuedOnce.contains(key)
                || !engine.committed().roundId().equals(roundId) || !counts(projected(), playerId, lifeSequence, advancement)) return;
        enqueueOnce(key, e -> counts(e.committed(), playerId, lifeSequence, advancement)
                ? e.proposeThreatMilestone(UUID.randomUUID(), roundId, playerId, lifeSequence, advancement)
                : e.proposeCheckpoint(UUID.randomUUID(), false));
    }

    /**
     * A human life stood inside the stronghold centred on {@code place} (要塞指针). Fire and forget like
     * {@link #threatMilestone}: a find already recorded, another life's late report or a monster's is never queued, and
     * one that went stale while queued commits a checkpoint instead. Returns whether the find is now queued (by this
     * call or an earlier one), so the caller may tell the player and need not report it again; false means nothing was
     * queued and the report may be retried.
     */
    public boolean strongholdFound(UUID roundId, UUID playerId, int lifeSequence, dev.rushorrot.core.round.StrongholdPlace place) {
        var key = "stronghold/" + playerId + "/" + place.x() + "/" + place.y() + "/" + place.z();
        if (queuedOnce.contains(key)) return true;
        if (engine == null || stopping || state != State.OPEN || competitionLocked()
                || !engine.committed().roundId().equals(roundId) || !newFind(projected(), playerId, lifeSequence, place)) return false;
        enqueueOnce(key, e -> newFind(e.committed(), playerId, lifeSequence, place)
                ? e.proposeStrongholdFound(UUID.randomUUID(), roundId, playerId, lifeSequence, place)
                : e.proposeCheckpoint(UUID.randomUUID(), false));
        // Still queued, or already drained into the transition in flight; neither when the queue refused it.
        return queuedOnce.contains(key) || !newFind(projected(), playerId, lifeSequence, place);
    }

    /**
     * A human life entered the round's End from its overworld through the End portal centred on {@code place}
     * (末地传送门公布). Queued once like {@link #strongholdFound}; one that went stale while queued commits a checkpoint
     * instead. True once nothing is left to report: queued (by this call or an earlier one), or meaningless (another
     * round, no longer this active human life). False while the round takes no event (a full checkpoint save, a frozen
     * round); the caller reports it again.
     */
    public boolean endPortalEntered(UUID roundId, UUID playerId, int lifeSequence, dev.rushorrot.core.round.EndPortalPlace place) {
        var key = "endportal/" + playerId + "/" + lifeSequence + "/" + place.x() + "/" + place.y() + "/" + place.z();
        if (queuedOnce.contains(key)) return true;
        if (engine == null || !engine.committed().roundId().equals(roundId) || !portalEntrant(projected(), playerId, lifeSequence)) return true;
        if (stopping || state != State.OPEN || competitionLocked()) return false;
        var entered = new EndPortalEntered(playerId, place);
        return enqueueOnce(key, e -> {
            if (!e.committed().roundId().equals(roundId) || !portalEntrant(e.committed(), playerId, lifeSequence))
                return e.proposeCheckpoint(UUID.randomUUID(), false);
            var transition = e.proposeEndPortalEntry(UUID.randomUUID(), roundId, playerId, place);
            endPortalProposals.put(transition.eventId(), entered);
            return transition;
        });
    }

    private static boolean portalEntrant(RoundSnapshot round, UUID playerId, int lifeSequence) {
        var player = round.participants().get(playerId);
        return (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE) && round.result() == null
                && player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.lifeSequence() == lifeSequence;
    }

    private static boolean newFind(RoundSnapshot round, UUID playerId, int lifeSequence, dev.rushorrot.core.round.StrongholdPlace place) {
        var player = round.participants().get(playerId);
        return (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE)
                && player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.lifeSequence() == lifeSequence
                && !place.equals(player.stronghold());
    }

    private static boolean counts(RoundSnapshot round, UUID playerId, int lifeSequence, String advancement) {
        var player = round.participants().get(playerId);
        return Bounty.MILESTONES.containsKey(advancement)
                && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE)
                && player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.lifeSequence() == lifeSequence
                && !player.threat().forLife(lifeSequence).milestones().contains(advancement);
    }

    private void requestAction(java.util.function.Supplier<RoundTransition> action, Consumer<Reply> reply, String success) {
        requestAction(null, action, reply, success);
    }

    /**
     * A player's request joins {@link #events} behind any write in flight and any event already queued, and is proposed
     * when it reaches the head, on the engine as committed by then but at the time it arrived (as a queued event is).
     * {@code reply} runs exactly once: refused here, refused at the head (by the same gates or by the rules), or with
     * the request's own commit. {@code admits} names the lobby player the request would bring into play, reserved
     * ({@link #admissionReserved}) while it waits; null for any other request.
     */
    private void requestAction(UUID admits, java.util.function.Supplier<RoundTransition> action, Consumer<Reply> reply,
            String success) {
        var refusal = requestRefusal();
        if (refusal != null) { reply.accept(refusal); return; }
        if (queuedRequests() >= REQUEST_BUDGET) { reply.accept(Reply.refused(Refusal.BUSY, "排队的玩家请求过多，请稍后重试。")); return; }
        events.add(new PlayerRequest(clock.nanoTime(), admits, action, reply, success));
        drainEvent();
    }

    /**
     * Why no player request may be taken now, asked when it arrives and again when it reaches the head of the queue; null
     * when it may. A write in flight is not a reason: the request waits for it.
     */
    private Reply requestRefusal() {
        if (fullCheckpointSaving) return Reply.refused(Refusal.BUSY, "正在保存完整对局，请稍候。");
        if (terminalCandidate != null || shutdownBoundary != null || adminBoundary != null) {
            return Reply.refused(Refusal.FROZEN, "本轮已冻结，不能开始新的竞技操作。");
        }
        if (state != State.OPEN || stopping || !adaptersReady) return blockedParticipation();
        if (recoveringCountdown) {
            return Reply.refused(Refusal.RESTART_WAIT, "正常重启倒计时仍在等待原已就绪玩家完成档案核验，请稍后加入或就绪。");
        }
        return null;
    }

    /** Proposes the request at the head of the queue and submits it, or answers it without a write. */
    private void take(PlayerRequest request) {
        var refusal = requestRefusal();
        if (refusal != null) { answer(request, refusal); return; }
        RoundTransition transition = null;
        Reply rejected = null;
        RuntimeException fault = null;
        eventTime = request.time();
        try { transition = request.action().get(); }
        catch (Refusal.Exception refused) { rejected = Reply.refused(refused.refusal(), refused.getMessage()); }
        catch (IllegalStateException | IllegalArgumentException error) { rejected = new Reply(false, error.getMessage()); }
        catch (RuntimeException error) { fault = error; }
        finally { eventTime = Long.MIN_VALUE; }
        if (rejected != null) { answer(request, rejected); return; }
        if (fault != null) {
            answer(request, Reply.refused(Refusal.SUSPENDED, "玩家请求应用失败：" + fault.getMessage()));
            fail("玩家请求应用失败", fault);
            return;
        }
        submit(transition, request.reply(), request.success());
    }

    /** Answers a request without a write; a failing reply is reported, never allowed to stop the queue behind it. */
    private void answer(PlayerRequest request, Reply reply) {
        try { request.reply().accept(reply); }
        catch (RuntimeException failure) { diagnostics.accept("玩家请求回调失败", failure); }
    }

    private int queuedRequests() {
        int count = 0;
        for (var event : events) if (event instanceof PlayerRequest) count++;
        return count;
    }

    private int criticalQueued() { return events.size() - queuedRequests(); }

    /** Removes every queued player request, leaving critical events in place, for its caller to answer. */
    private List<PlayerRequest> takeQueuedRequests() {
        var taken = new java.util.ArrayList<PlayerRequest>();
        events.removeIf(event -> event instanceof PlayerRequest request && taken.add(request));
        return taken;
    }

    /** Answers requests that will never be proposed; one failing reply does not keep the others from theirs. */
    private void refuse(List<PlayerRequest> requests, Reply refusal) {
        for (var request : requests) {
            try { request.reply().accept(refusal); }
            catch (RuntimeException failure) { diagnostics.accept("排队请求的拒绝回调失败", failure); }
        }
    }

    private Reply blockedParticipation() {
        if (stopping) return Reply.refused(Refusal.FROZEN, status());
        return state == State.OPEN ? Reply.refused(Refusal.NOT_READY, ADAPTERS_PENDING) : Reply.refused(Refusal.SUSPENDED, status());
    }

    /** Connection state is reconciled after the current durable transition. */
    public void onOnline(UUID playerId, String name, boolean connected) {
        if (stopping) return;
        if (connected) online.put(playerId, name);
        else online.remove(playerId);
        if (fullCheckpointSaving) return;
        if (shutdownBoundary != null || adminBoundary != null) return;
        if (terminalCandidate != null && !terminalQueued) return;
        boolean awaitingProof = restoredReady.contains(playerId);
        if (awaitingProof && !connected) {
            restoredReady.remove(playerId);
            UUID recoveredRound = engine.committed().roundId();
            enqueue(e -> {
                var current = e.committed(); var saved = current.participants().get(playerId);
                return current.roundId().equals(recoveredRound) && current.phase() == RoundPhase.COUNTDOWN && saved != null && saved.ready()
                        ? e.proposeRestoredReady(UUID.randomUUID(), recoveredRound, playerId, name, false)
                        : e.proposeCheckpoint(UUID.randomUUID(), false);
            });
            return;
        }
        if (recoveringCountdown || awaitingProof) return;
        if (adaptersReady && engine != null && (engine.committed().participants().containsKey(playerId)
                || pendingTransition != null && pendingTransition.after().participants().containsKey(playerId))) {
            enqueueConnection(playerId, new ConnectionReport(name, connected));
        }
    }

    /**
     * Adapters may repeat the same connection report every tick (for example while a held death keeps the profile
     * locked), so a report that would not change what the engine is heading to is dropped instead of filling the
     * critical event queue while a commit is slow. Distinct reports, such as a quick leave and rejoin, still queue in
     * order because a deployed monster's disconnect ends its sortie.
     */
    private void enqueueConnection(UUID playerId, ConnectionReport report) {
        var queued = queuedConnections.get(playerId);
        if (queued != null ? queued.sameAs(report) : events.isEmpty() && report.matches(projected().participants().get(playerId))) return;
        queuedConnections.put(playerId, report);
        if (!enqueueAt(clock.nanoTime(), e -> {
            if (queuedConnections.get(playerId) == report) queuedConnections.remove(playerId);
            return e.proposeOnline(UUID.randomUUID(), playerId, report.name(), report.connected());
        }) && queuedConnections.get(playerId) == report) queuedConnections.remove(playerId);
    }

    /** The participants the engine reaches once the in-flight transition commits; queued events are not included. */
    private RoundSnapshot projected() {
        return pendingTransition != null ? pendingTransition.after() : engine.committed();
    }

    private long engineTime() {
        if (eventTime != Long.MIN_VALUE) return eventTime;
        if (adminBoundary != null) return adminBoundary;
        if (failureBoundary != null) return failureBoundary;
        if (shutdownBoundary != null) return shutdownBoundary;
        return clock.nanoTime();
    }

    private void enqueue(Function<RoundEngine, RoundTransition> action) {
        enqueueAt(clock.nanoTime(), action);
    }

    /**
     * Queues {@code action} unless an event under {@code key} is already waiting, so callers that ask again before it
     * applies (a periodic reconcile, repeated bolts on one sortie) queue it once. The key is released when the event
     * applies or is refused here; {@link #installRecovery} drops it together with the queue it belonged to. Returns
     * whether the event is taken: queued now (even if it already applied within this call), or still waiting under
     * {@code key}; false only when the queue refused it.
     */
    private boolean enqueueOnce(String key, Function<RoundEngine, RoundTransition> action) {
        if (!queuedOnce.add(key)) return true;
        if (enqueueAt(clock.nanoTime(), e -> { queuedOnce.remove(key); return action.apply(e); })) return true;
        queuedOnce.remove(key);
        return false;
    }

    // Keys of the enqueueOnce events still in the event queue; namespaced per caller ("move/", "strike/", "milestone/").
    private final java.util.Set<String> queuedOnce = new java.util.HashSet<>();

    private boolean enqueueAt(long time, Function<RoundEngine, RoundTransition> action) {
        return enqueueAt(time, action, ignored -> {});
    }

    private boolean enqueueAt(long time, Function<RoundEngine, RoundTransition> action, Consumer<Reply> reply) {
        if (stopping || state != State.OPEN || !adaptersReady) return false;
        if (adminBoundary != null || shutdownBoundary != null && time > shutdownBoundary) return false;
        if (criticalQueued() >= EVENT_BUDGET) { fail("关键事件队列超出预算", new IllegalStateException("保留存档并停止比赛")); return false; }
        events.add(new CriticalEvent(time, action, reply));
        drainEvent();
        return true;
    }

    /**
     * Takes queued entries until one of them starts a durable write or the queue is empty: a critical event always
     * writes, a player request refused at the head does not and the next entry follows at once. Reentrant calls (a
     * reply queueing another request, a write completing on this thread) return and leave the entry to this loop.
     */
    private void drainEvent() {
        if (draining) return;
        draining = true;
        try {
            while (!mutationPending() && !events.isEmpty() && state == State.OPEN) {
                var next = events.remove();
                if (next instanceof PlayerRequest request) { take(request); continue; }
                var event = (CriticalEvent) next;
                eventTime = event.time();
                try { submit(event.action().apply(engine), event.reply(), ""); }
                catch (RuntimeException error) { fail("关键事件应用失败", error); }
                finally { eventTime = Long.MIN_VALUE; }
            }
        } finally { draining = false; }
    }

    public void celebrationComplete(UUID roundId) {
        if (stopping || state != State.OPEN || !adaptersReady || mutationPending() || !events.isEmpty()
                || engine == null || !engine.committed().roundId().equals(roundId)) return;
        var round = engine.committed();
        if ((round.phase() == RoundPhase.SETTLING || round.phase() == RoundPhase.CELEBRATING)
                && round.result() != null && round.result().kind() == dev.rushorrot.core.round.RoundResult.Kind.COMPLETED) {
            submit(engine.proposeCelebrationComplete(UUID.randomUUID()));
        }
    }

    public void tick() {
        if (shutdownBoundary != null || terminalCandidate != null && !terminalQueued) return;
        flushDamageCoins(false);
        if (stopping || state != State.OPEN || unsupportedPhase || mutationPending()) return;
        if (!events.isEmpty()) { drainEvent(); return; }
        if (recoveringCountdown) {
            long now = clock.nanoTime();
            if (now - lastCheckpointNanos >= CHECKPOINT_NANOS) {
                lastCheckpointNanos = now;
                submit(engine.proposeCheckpoint(UUID.randomUUID(), false));
            }
            return;
        }
        if (assemblyGuard != null && engine.committed().phase() == RoundPhase.COUNTDOWN) {
            for (var player : engine.committed().participants().values()) {
                if (player.ready() && player.online() && !assemblyGuard.test(player.id())) {
                    submit(engine.proposeAssembly(UUID.randomUUID(), engine.committed().roundId(), player.id(), player.name(), null, false)); return;
                }
            }
        }
        var round = engine.committed();
        for (var participant : round.participants().values()) {
            var name = online.get(participant.id());
            boolean connected = name != null;
            // A newly admitted life deliberately remains offline until the profile adapter unlocks it.
            if (participant.role() == dev.rushorrot.core.round.ParticipantRole.HUMAN_ACTIVE && !participant.online() && connected) continue;
            if (restoredReady.contains(participant.id()) && !participant.online() && connected) continue;
            // A life that left while still entering is no longer present; its admission will not come.
            if (participant.online() != connected || participant.entering() && !connected
                    || connected && !participant.name().equals(name)) {
                submit(engine.proposeOnline(UUID.randomUUID(), participant.id(),
                        connected ? name : participant.name(), connected));
                return;
            }
        }
        long now = clock.nanoTime();
        if (now - lastCheckpointNanos >= CHECKPOINT_NANOS) {
            lastCheckpointNanos = now;
            if (adaptersReady) {
                var eligible = assemblyGuard == null ? null : engine.committed().participants().keySet().stream()
                        .filter(assemblyGuard).collect(java.util.stream.Collectors.toSet());
                // Only with no event queued or in flight, so no End portal entry is still on its way: an entrant counts
                // in the End from the first tick after its entry commits, never before.
                submit(engine.proposeTick(UUID.randomUUID(), eligible, java.util.Set.copyOf(totemAttendance.apply(engine.committed())),
                        java.util.Set.copyOf(endPresence.apply(engine.committed()))));
            }
            else submit(engine.proposeCheckpoint(UUID.randomUUID(), false));
        }
    }

    private void submit(RoundTransition transition) {
        submit(transition, result -> {}, "");
    }

    private void submit(RoundTransition transition, Consumer<Reply> reply, String success) {
        submit(transition, null, reply, success);
    }

    private void submit(RoundTransition transition, AdminAudit audit, Consumer<Reply> reply, String success) {
        pendingTransition = transition;
        var after = transition.after();
        var write = supplyIo(() -> audit == null ? commitTransition(transition) : store.commitAdmin(new SnapshotWrite(
                after.roundId(), transition.before().version(), after.version(), RoundSnapshotCodec.encode(after),
                transition.eventId(), transition.eventType()), audit));
        pendingWrite = write;
        write.whenComplete((result, error) -> callbacks.execute(() -> {
            if (stopping || pendingWrite != write || pendingTransition != transition) return;
            pendingWrite = null;
            pendingTransition = null;
            complete(transition, result, error);
            if (state == State.OPENING) state = State.OPEN;
            // The queue moves on even if the reply throws; the failure still reaches the executor as before.
            try { reply.accept(state == State.OPEN ? new Reply(true, success) : Reply.refused(Refusal.SUSPENDED, problem)); }
            finally { drainEvent(); }
        }));
    }

    private CommitResult commitTransition(RoundTransition transition) throws Exception {
        var after = transition.after();
        var write = new SnapshotWrite(after.roundId(), transition.before().version(), after.version(),
                RoundSnapshotCodec.encode(after), transition.eventId(), transition.eventType());
        if (transition.before().result() == null && transition.after().result() != null && terminalCandidate != null) {
            return store.commitTerminal(write, new EvidenceWrite(terminalCandidate.roundId(), terminalCandidate.eventId(),
                    "COMBAT", CombatEventCodec.encode(terminalCandidate)), firstDragonId,
                    // Only the winner's look is kept: a kill the arbiter credited to nobody has no finisher to show.
                    terminalFinisher != null && terminalFinisher.playerId().equals(after.result().winner()) ? terminalFinisher : null);
        }
        return store.commit(write);
    }

    private void complete(RoundTransition transition, CommitResult result, Throwable error) {
        // Before the listener: the stack it projects is the committed balance alone, without a flicker.
        releaseTotemSave(transition.eventId());
        if (error == null && (result == CommitResult.APPLIED || result == CommitResult.DUPLICATE)) {
            if (!engine.accept(transition)) fail("轮次提交回调标签已过期", new IllegalStateException("旧轮次回调被拒绝"));
            else if (!stopping && state != State.FAILED) {
                if (transition.after().phase() != RoundPhase.COUNTDOWN) { recoveringCountdown = false; restoredReady.clear(); }
                committedEventType = transition.eventType();
                committedEndPortalEntry = endPortalProposals.remove(transition.eventId());
                try { committedListener.accept(transition.before(), transition.after()); }
                catch (RuntimeException failure) { fail("已持久化状态的玩家应用失败", failure); }
                finally { committedEventType = ""; committedEndPortalEntry = null; }
            }
        }
        else {
            endPortalProposals.remove(transition.eventId());
            engine.reject(transition, "持久化失败");
            fail("轮次提交失败", error != null ? error : new IllegalStateException("状态版本已过期"));
        }
    }

    /**
     * Normal shutdown is the sole lifecycle barrier: drain accepted writes,
     * save the final checkpoint, then close the worker's database connection.
     * No worker callback needs the blocked server thread to complete this drain.
     */
    @Override
    public void close() throws Exception {
        if (stopping) return;
        long shutdownTime = shutdownBoundary == null ? clock.nanoTime() : shutdownBoundary;
        // A queued request's success would act on the world, which is going away: it is answered, never proposed. Taken
        // before the final flush, whose events drain the queue; answered once stopping refuses whatever a reply asks.
        var frozen = takeQueuedRequests();
        if (terminalCandidate != null && !terminalQueued) finishDamageBatch(terminalCandidate.roundId(), terminalCandidate.batchId());
        else flushDamageCoinsAt(shutdownTime);
        stopping = true;
        Throwable failure = null;
        try {
            refuse(frozen, Reply.refused(Refusal.FROZEN, "服务器正在停止，排队的请求未执行。"));
            if (pendingRecoveryWrite != null) {
                installRecovery(pendingRecoveryWrite.get());
                pendingRecoveryWrite = null;
            }
            if (engine == null && state != State.FAILED) {
                eventTime = shutdownTime;
                install(opening.get());
                eventTime = Long.MIN_VALUE;
            }
            if (pendingWrite != null) {
                var transition = pendingTransition;
                try { complete(transition, pendingWrite.get(), null); }
                catch (Exception error) { complete(transition, null, error); throw error; }
                if (engine.committed().phase() == RoundPhase.RECOVERY_REQUIRED) throw new IllegalStateException(problem);
                pendingWrite = null;
                pendingTransition = null;
            }
            if (pendingAdminWrite != null) {
                try { pendingAdminWrite.get(); }
                catch (java.util.concurrent.ExecutionException failedRequest) {
                    if (!(rootCause(failedRequest) instanceof IllegalArgumentException)) throw failedRequest;
                }
                pendingAdminWrite = null;
            }
            if (pendingRotationWrite != null) {
                requireCommitted(pendingRotationWrite.get());
                eventTime = shutdownTime;
                installNextRound(pendingNextRound);
                eventTime = Long.MIN_VALUE;
                pendingRotationWrite = null;
                pendingNextRound = null;
            }
            while (!events.isEmpty() && engine.committed().phase() != RoundPhase.RECOVERY_REQUIRED) {
                var event = (CriticalEvent) events.remove();
                eventTime = event.time();
                var transition = event.action().apply(engine);
                eventTime = Long.MIN_VALUE;
                var result = supplyIo(() -> commitTransition(transition)).get();
                complete(transition, result, null);
                requireCommitted(result);
                event.reply().accept(new Reply(true, ""));
            }
            // Every accepted evidence write precedes this barrier on the single IO worker.
            // A failed evidence write must never be followed by a clean-stop marker.
            supplyIo(() -> null).get();
            if (evidenceFailure != null) throw new IllegalStateException("战斗证据保存未完成", evidenceFailure);
            if (state == State.OPEN && !recoveringCountdown && assemblyGuard != null && engine.committed().phase() == RoundPhase.COUNTDOWN) {
                for (var player : java.util.List.copyOf(engine.committed().participants().values())) {
                    if (engine.committed().phase() != RoundPhase.COUNTDOWN) break;
                    if (player.ready() && player.online() && !(stopAssemblyEligible == null ? assemblyGuard.test(player.id()) : stopAssemblyEligible.contains(player.id()))) {
                        eventTime = shutdownTime;
                        var cancelled = engine.proposeAssembly(UUID.randomUUID(), engine.committed().roundId(), player.id(), player.name(), null, false);
                        eventTime = Long.MIN_VALUE;
                        var result = supplyIo(() -> commitTransition(cancelled)).get(); requireCommitted(result); complete(cancelled, result, null);
                    }
                }
            }
            if (state == State.OPEN && !unsupportedPhase) {
                eventTime = shutdownTime;
                var transition = engine.proposeCheckpoint(UUID.randomUUID(), true);
                eventTime = Long.MIN_VALUE;
                var after = transition.after();
                var result = supplyIo(() -> store.commit(new SnapshotWrite(after.roundId(),
                        transition.before().version(), after.version(), RoundSnapshotCodec.encode(after),
                        transition.eventId(), transition.eventType()))).get();
                requireCommitted(result);
                if (!engine.accept(transition)) throw new IllegalStateException("停服保存回调标签已过期");
            }
        } catch (Throwable error) {
            failure = error;
        } finally {
            eventTime = Long.MIN_VALUE;
            try {
                supplyIo(() -> { if (store != null) store.close(); return null; }).get();
                if (evidenceFailure != null) throw new IllegalStateException("战斗证据保存未完成", evidenceFailure);
            }
            catch (Throwable error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
            io.shutdown();
            clearTotemSaves();
            state = State.CLOSED;
        }
        if (failure != null) throw new IllegalStateException("比赛正常停服保存未完成，请保留数据库并检查日志", failure);
    }

    /** Capture the stop time before the platform drains profile, recording and world IO. */
    public void prepareStop() {
        if (shutdownBoundary == null) {
            shutdownBoundary = clock.nanoTime();
            if (assemblyGuard != null) stopAssemblyEligible = online.keySet().stream().filter(assemblyGuard).collect(java.util.stream.Collectors.toSet());
        }
        if (terminalCandidate != null && !terminalQueued) finishDamageBatch(terminalCandidate.roundId(), terminalCandidate.batchId());
        // Buffered damage still belongs to the sorties it was dealt in; credit it inside the stop boundary.
        else flushDamageCoinsAt(shutdownBoundary);
    }

    private void fail(String prefix, Throwable error) {
        if (failureBoundary == null) failureBoundary = clock.nanoTime();
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
        problem = prefix + "：" + (cause == null ? "未知错误" : cause.getMessage()) + "。" + StorageFailure.advice(error);
        state = State.FAILED;
        diagnostics.accept(problem, cause);
        // Critical events stay queued as they were; a player's request will not be proposed in this session.
        refuse(takeQueuedRequests(), Reply.refused(Refusal.SUSPENDED, problem));
    }

    private <T> CompletableFuture<T> supplyIo(IoAction<T> action) {
        return CompletableFuture.supplyAsync(() -> {
            try { return action.run(); }
            catch (Exception error) { throw new CompletionException(error); }
        }, io);
    }

    private static Throwable rootCause(Throwable error) {
        while ((error instanceof CompletionException || error instanceof java.util.concurrent.ExecutionException)
                && error.getCause() != null) error = error.getCause();
        return error;
    }

    private static void requireCommitted(CommitResult result) {
        if (result != CommitResult.APPLIED && result != CommitResult.DUPLICATE) {
            throw new IllegalStateException("数据库状态版本已过期");
        }
    }
    private record Loaded(RoundSnapshot snapshot, boolean fresh, long endEntrants) {}
    /** An entry of {@link #events}, run at {@code time}: when it arrived, or the earlier moment a critical event replays. */
    private sealed interface QueuedEvent permits CriticalEvent, PlayerRequest { long time(); }
    /**
     * Must produce a transition; failing to apply fails the session. {@code reply} hears once the event's transition
     * (or the checkpoint it fell back to) is committed.
     */
    private record CriticalEvent(long time, Function<RoundEngine, RoundTransition> action, Consumer<Reply> reply)
            implements QueuedEvent {
        CriticalEvent(long time, Function<RoundEngine, RoundTransition> action) { this(time, action, ignored -> {}); }
    }
    /** A player's request ({@link #requestAction}); refused at the head without a write when it no longer holds. */
    private record PlayerRequest(long time, UUID admits, Supplier<RoundTransition> action, Consumer<Reply> reply,
            String success) implements QueuedEvent {}

    /** Compared by identity in {@link #queuedConnections}: equal reports may be queued more than once. */
    private record ConnectionReport(String name, boolean connected) {
        boolean sameAs(ConnectionReport other) {
            return connected == other.connected && (!connected || name.equals(other.name));
        }

        boolean matches(Participant participant) {
            // A life still entering is present though not online: its disconnect is news to the engine.
            return participant != null && (connected ? participant.online() && participant.name().equals(name)
                    : !participant.connected());
        }
    }
    @FunctionalInterface private interface IoAction<T> { T run() throws Exception; }
}
