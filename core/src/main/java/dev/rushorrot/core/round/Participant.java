package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.Consumer;

public record Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                          long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                          int revivalCharges,
                          MonsterRole monsterRole,
                          long monsterCooldownNanos, int monsterDeploymentSequence,
                          Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                          long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                          WitchRecord witch, Sortie sortie, boolean shelterWaived, Trophies trophies,
                          PlayerSkin skin, MonsterKills monsterKills, StrongholdPlace stronghold) {
    public Participant {
        Objects.requireNonNull(monsterKills);
        Objects.requireNonNull(threat); Objects.requireNonNull(witch); Objects.requireNonNull(sortie);
        Objects.requireNonNull(trophies);
        Objects.requireNonNull(wallet); Objects.requireNonNull(role);
        // Only a monster out hunting knows its quarry; only a paused sortie's body keeps the tier in the camp.
        if (role == ParticipantRole.MONSTER_LOBBY) sortie = wallet.hasParkedBody() ? sortie.paused() : Sortie.NONE;
        else if (role != ParticipantRole.MONSTER_DEPLOYED) sortie = Sortie.NONE;
        // A camp monster leaves only onto a chosen human, so a deployed one always has a quarry and a tier of 1–5.
        else if (sortie.quarry().isEmpty()) throw new IllegalArgumentException("A deployed monster must hunt a quarry");
        huntLocks = Map.copyOf(Objects.requireNonNull(huntLocks));
        if (huntLocks.size() > MAX_HUNT_LOCKS || huntLocks.values().stream().anyMatch(remaining -> remaining <= 0)) {
            throw new IllegalArgumentException("Invalid hunt locks");
        }
        if (entering && online) throw new IllegalArgumentException("An admitted session is no longer entering");
        Objects.requireNonNull(wallet);
        if (lifeHumanNanos < 0 || lifeHumanNanos > humanNanos) throw new IllegalArgumentException("Invalid life survival time");
        Objects.requireNonNull(id); Objects.requireNonNull(role); Objects.requireNonNull(name);
        Objects.requireNonNull(monsterRole);
        monsterSkillReadyAtMillis = Map.copyOf(Objects.requireNonNull(monsterSkillReadyAtMillis));
        if (monsterSkillReadyAtMillis.values().stream().anyMatch(readyAt -> readyAt < 0)) {
            throw new IllegalArgumentException("Invalid monster skill cooldown");
        }
        requireName(name);
        if (humanNanos < 0 || joinedAtChallengeNanos < -1 || lifeSequence < 0
                || revivalCharges < 0 || monsterCooldownNanos < 0 || monsterDeploymentSequence < 0) {
            throw new IllegalArgumentException("Invalid participant counters");
        }
        if (role == ParticipantRole.HUMAN_ACTIVE && (joinedAtChallengeNanos < 0 || lifeSequence == 0)) {
            throw new IllegalArgumentException("Human identity requires an admitted life");
        }
        if (ready && role != ParticipantRole.LOBBY) throw new IllegalArgumentException("Only lobby players can be ready");
    }

    static void requireName(String name) {
        if (name.isBlank() || name.length() > 64 || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid participant name");
        }
    }

    /** A participant that has found no stronghold this round. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                       WitchRecord witch, Sortie sortie, boolean shelterWaived, Trophies trophies,
                       PlayerSkin skin, MonsterKills monsterKills) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, sortie,
                shelterWaived, trophies, skin, monsterKills, null);
    }

    /** A participant whose skin is unknown and who has killed no human as a monster. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                       WitchRecord witch, Sortie sortie, boolean shelterWaived, Trophies trophies) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, sortie,
                shelterWaived, trophies, null, MonsterKills.NONE);
    }

    /** A participant that owns no heads. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                       WitchRecord witch, Sortie sortie, boolean shelterWaived) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, sortie,
                shelterWaived, Trophies.NONE);
    }

    /** A participant whose 初入荒野 an administrator has not ended. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                       WitchRecord witch, Sortie sortie) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, sortie, false);
    }

    /** A participant out on no personal hunt. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                       WitchRecord witch) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, Sortie.NONE);
    }

    /** Bounded like the snapshot's participant table: one lock per human at most. */
    public static final int MAX_HUNT_LOCKS = 10_000;

    /** A participant the camp witch remembers nothing of. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, WitchRecord.NONE);
    }

    /** A participant that holds no hunt lock. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering, HumanThreat threat) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, Map.of(), WitchRecord.NONE);
    }

    /** A participant whose current life has shown no threat yet. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet,
                       long lifeHumanNanos, boolean entering) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, HumanThreat.NONE);
    }

    /** A participant that is not waiting for the profile adapter; stored snapshots never are. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet, long lifeHumanNanos) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, lifeHumanNanos, false);
    }

    /** A participant whose current human life has not yet accrued survival time. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis, MonsterWallet wallet) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, wallet, 0);
    }

    /** Compatibility for callers and snapshots from before the monster coin economy. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       int revivalCharges,
                       MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence, revivalCharges,
                monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                monsterSkillReadyAtMillis, MonsterWallet.EMPTY);
    }

    /** Compatibility for the former single, non-stacking entitlement. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       boolean revivalEntitled, MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence,
                       Map<MonsterSkill, Long> monsterSkillReadyAtMillis) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence,
                revivalEntitled ? 1 : 0, monsterRole, monsterCooldownNanos,
                monsterDeploymentSequence, monsterSkillReadyAtMillis);
    }

    public boolean revivalEntitled() { return revivalCharges > 0; }

    /**
     * Progress toward the witch's totem trade ({@link TotemTrade}): this round's net spending at the witch and the
     * creeper booth since the player last bought a totem from her, across monster lives. A revival keeps it and only
     * that trade starts it over; a totem won any other way leaves it as it is.
     */
    public int totemSpending() {
        return (int) Math.min(Integer.MAX_VALUE, (long) witch.spent() + wallet.netSpent());
    }

    /** One revival totem bought from the witch: one coin, one charge, and the progress that opened the trade used up. */
    Participant tradeTotem() {
        var paid = wallet.tradeTotem();
        return addRevivalCharges(1).copy(c -> { c.wallet = paid; c.witch = witch.withSpent(0); });
    }

    /**
     * Became a human after the challenge clock had started. A join while the clock still stood at zero (humans
     * still entering, or all of them away) counts as an opening entrant, like those who joined at the start: that
     * clock only stands still before anyone plays, which is always inside the dusk pact, so nothing is lost.
     */
    public boolean lateEntrant() { return joinedAtChallengeNanos > 0; }

    /**
     * Present on the server. {@link #online} additionally means the profile adapter has admitted this
     * body; a life still {@link #entering} is present but not yet playing, so it accrues no time.
     */
    public boolean connected() { return online || entering; }

    /** A committed human life whose connected player still waits for the profile adapter's unlock. */
    Participant awaitingAdmission() {
        return copy(c -> { c.online = false; c.entering = connected(); });
    }

    Participant withThreat(HumanThreat value) { return copy(c -> c.threat = value); }

    Participant withWallet(MonsterWallet value) { return copy(c -> c.wallet = value); }

    /** Preserve participation history; this generation grants no further life or monster actions. */
    public Participant exitCompetition(ParticipantRole destination) {
        if (!destination.isExcluded()) throw new IllegalArgumentException("退出身份必须为主动退出或取消资格");
        // Deliberately not a copy(): only the history survives, so any field added later is cleared on exit.
        return new Participant(id, name, destination, connected(), false, humanNanos, joinedAtChallengeNanos,
                lifeSequence, 0, monsterRole, 0,
                monsterDeploymentSequence, Map.of()).withRecordOf(this);
    }

    /**
     * The skin, the kill tally and the stronghold found that the round's records keep, carried over to a participant
     * rebuilt for a new identity.
     */
    Participant withRecordOf(Participant from) {
        return copy(c -> { c.skin = from.skin; c.monsterKills = from.monsterKills; c.stronghold = from.stronghold; });
    }

    /** The stronghold this participant found this round, if any; a newer find replaces it, across lives and roles. */
    public Optional<StrongholdPlace> strongholdFound() { return Optional.ofNullable(stronghold); }

    Participant withStronghold(StrongholdPlace value) { return copy(c -> c.stronghold = value); }

    /** The skin seen as this participant entered; an unknown one never forgets a skin already seen. */
    Participant withSkinSeen(PlayerSkin value) { return value == null ? this : copy(c -> c.skin = value); }

    /** One more human killed while a monster, at {@code challengeNanos}. */
    Participant creditMonsterKill(long challengeNanos) { return copy(c -> c.monsterKills = monsterKills.plus(challengeNanos)); }

    Participant withMonsterKills(MonsterKills value) { return copy(c -> c.monsterKills = value); }

    /** Compatibility for snapshots/callers before durable per-skill cooldowns. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       boolean revivalEntitled, MonsterRole monsterRole,
                       long monsterCooldownNanos, int monsterDeploymentSequence) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence,
                revivalEntitled, monsterRole, monsterCooldownNanos,
                monsterDeploymentSequence, Map.of());
    }

    /** New participants and identity callers retain the default selections until a lobby choice is committed. */
    public Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                       long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                       boolean revivalEntitled) {
        this(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence,
                revivalEntitled, MonsterRole.ZOMBIE, 0, 0);
    }

    public Participant withSession(String newName, boolean connected) {
        return copy(c -> { c.name = newName; c.online = connected; c.entering = false; });
    }

    public Participant withReady(boolean value) { return copy(c -> c.ready = value); }

    /**
     * This participant in {@code value}, as a snapshot edit outside the rules. A deployed monster needs a quarry, so it
     * is never reached this way: see {@link #deployedOn}.
     */
    public Participant withRole(ParticipantRole value) {
        if (value == ParticipantRole.MONSTER_DEPLOYED) {
            throw new IllegalArgumentException("A deployed monster needs its sortie: use deployedOn");
        }
        // The shelter waiver is deliberately not carried over: a role change leaves it false.
        return copy(c -> { c.role = value; c.ready = false; c.shelterWaived = false; });
    }

    /**
     * This participant as a monster out on {@code value}, every other field kept except as {@link #withRole} leaves
     * them: a snapshot edit outside the rules, for setting a round up directly. It counts no deployment and draws no
     * kit; a camp monster's real departure is {@link RoundEngine#proposePersonalHunt}.
     */
    public Participant deployedOn(Sortie value) {
        return copy(c -> { c.role = ParticipantRole.MONSTER_DEPLOYED; c.ready = false; c.shelterWaived = false; c.sortie = value; });
    }

    Participant accrue(long elapsed) {
        return copy(c -> {
            c.humanNanos = Math.addExact(humanNanos, elapsed);
            c.lifeHumanNanos = Math.addExact(lifeHumanNanos, elapsed);
        });
    }

    Participant start(long joinedAt) {
        // Survival time is per life: the opening start and a mid-round join begin from zero.
        return copy(c -> {
            c.role = ParticipantRole.HUMAN_ACTIVE; c.ready = false; c.joinedAtChallengeNanos = joinedAt;
            c.lifeSequence = Math.max(1, lifeSequence); c.lifeHumanNanos = 0; c.entering = false;
            c.sortie = Sortie.NONE; c.shelterWaived = false;
        });
    }

    Participant selectMonsterRole(MonsterRole selection) {
        return copy(c -> { c.ready = false; c.monsterRole = selection; });
    }

    Participant monsterLobby(long cooldown) {
        return copy(c -> {
            c.role = ParticipantRole.MONSTER_LOBBY; c.ready = false; c.monsterCooldownNanos = cooldown; c.entering = false;
        });
    }

    Participant withRevivalEntitlement(boolean entitled) {
        return copy(c -> c.revivalCharges = entitled ? Math.max(1, revivalCharges) : 0);
    }

    Participant addRevivalCharges(int count) {
        if (count <= 0 || count > Integer.MAX_VALUE - revivalCharges) {
            throw new IllegalArgumentException("发放次数必须为正整数，且累计次数不能超过 " + Integer.MAX_VALUE + "。");
        }
        return copy(c -> c.revivalCharges = revivalCharges + count);
    }

    /** An administrator takes back {@code count} charges; the balance never goes below zero. */
    Participant removeRevivalCharges(int count) {
        if (count <= 0 || count > revivalCharges) {
            throw new IllegalArgumentException("收回数量必须为正整数，且不能超过现有的 " + revivalCharges + " 个。");
        }
        return copy(c -> c.revivalCharges = revivalCharges - count);
    }

    /** An administrator sets the remaining deployment cooldown. */
    Participant withMonsterCooldown(long nanos) {
        if (nanos < 0) throw new IllegalArgumentException("冷却时间不能为负数。");
        return copy(c -> c.monsterCooldownNanos = nanos);
    }

    /** An administrator ended this life's 初入荒野; only a first life is ever sheltered, so it never needs resetting. */
    Participant waiveShelter() { return copy(c -> c.shelterWaived = true); }

    /** One charge spent where the human stands (a revival totem saved this life); the life itself goes on. */
    Participant spendRevivalCharge() {
        if (revivalCharges == 0) throw new IllegalStateException("No revival charge to spend");
        return copy(c -> c.revivalCharges = revivalCharges - 1);
    }

    /**
     * The monster's new human life. A connected player stays entering, offline until the platform confirms it landed;
     * one who is away stays plain offline and resumes like any reconnecting human.
     */
    Participant revive() {
        int life = Math.addExact(lifeSequence, 1);
        // Revival supplies are the one purchase that outlives the monster: they go with the life the altar starts.
        var supplies = new java.util.EnumMap<ShopOffer, Integer>(ShopOffer.class);
        wallet.order().forEach((offer, count) -> { if (offer.revival()) supplies.put(offer, count); });
        // The witch remembers what this monster spent: the wallet goes, the progress toward her totem trade stays.
        var record = (supplies.isEmpty() ? witch : witch.supplied(life, supplies)).withSpent(totemSpending());
        return copy(c -> {
            c.role = ParticipantRole.HUMAN_ACTIVE; c.online = false; c.ready = false;
            c.lifeSequence = life; c.revivalCharges = revivalCharges - 1;
            // A revived human starts a new life with no survival time; coins, other paid goods and hunt locks never
            // outlive the monster.
            c.monsterCooldownNanos = 0; c.wallet = MonsterWallet.EMPTY; c.lifeHumanNanos = 0;
            c.entering = online; c.huntLocks = Map.of(); c.witch = record;
            c.sortie = Sortie.NONE; c.shelterWaived = false; c.trophies = trophies.revived(life);
        });
    }

    /** Leaves the camp on {@code onto}: the role and the sortie change together, so no deployed monster lacks a quarry. */
    Participant deployMonster(Sortie onto) {
        return copy(c -> {
            c.role = ParticipantRole.MONSTER_DEPLOYED; c.ready = false; c.monsterCooldownNanos = 0;
            c.monsterDeploymentSequence = Math.addExact(monsterDeploymentSequence, 1);
            c.entering = false; c.sortie = onto;
        });
    }

    Participant elapseMonsterCooldown(long elapsed) {
        return copy(c -> c.monsterCooldownNanos = Math.max(0, monsterCooldownNanos - Math.min(monsterCooldownNanos, elapsed)));
    }

    /** Remaining nanoseconds before this monster may hunt {@code human} again; zero when it may. */
    public long huntLockNanos(UUID human) {
        return huntLocks.getOrDefault(Objects.requireNonNull(human), 0L);
    }

    /** Locks {@code human} for {@code nanos} from now; a fresh defeat restarts the wait, never stacks it. */
    Participant withHuntLock(UUID human, long nanos) {
        Objects.requireNonNull(human);
        if (nanos <= 0) return this;
        var locks = new LinkedHashMap<>(huntLocks);
        locks.put(human, nanos);
        return withHuntLocks(locks);
    }

    /** Live server time passes for every lock; one that runs out is forgotten. */
    Participant elapseHuntLocks(long elapsed) {
        if (huntLocks.isEmpty() || elapsed <= 0) return this;
        var locks = new LinkedHashMap<UUID, Long>();
        huntLocks.forEach((human, remaining) -> { if (remaining > elapsed) locks.put(human, remaining - elapsed); });
        return withHuntLocks(locks);
    }

    Participant withSortie(Sortie value) { return copy(c -> c.sortie = value); }

    /** The human this monster was sent onto from the camp: present exactly while it is deployed. */
    public Optional<UUID> quarry() { return sortie.quarry(); }

    Participant withTrophies(Trophies value) { return copy(c -> c.trophies = value); }

    Participant withWitch(WitchRecord value) { return copy(c -> c.witch = value); }

    Participant withHuntLocks(Map<UUID, Long> locks) { return copy(c -> c.huntLocks = locks); }

    /** Wall-clock deadline: disconnect, role changes, death and server downtime do not reset it. */
    public long monsterSkillRemainingMillis(MonsterSkill skill, long nowEpochMillis) {
        Objects.requireNonNull(skill);
        if (nowEpochMillis < 0) throw new IllegalArgumentException("Invalid epoch millis");
        return Math.max(0, monsterSkillReadyAtMillis.getOrDefault(skill, 0L) - nowEpochMillis);
    }

    Participant withMonsterSkillReadyAt(MonsterSkill skill, long readyAtEpochMillis) {
        var cooldowns = new LinkedHashMap<>(monsterSkillReadyAtMillis);
        Objects.requireNonNull(skill);
        if (readyAtEpochMillis == 0) cooldowns.remove(skill);
        else cooldowns.put(skill, readyAtEpochMillis);
        return copy(c -> c.monsterSkillReadyAtMillis = cooldowns);
    }

    /** Runs {@code change} against a mutable copy of every field, then builds the result through the canonical constructor. */
    private Participant copy(Consumer<Copy> change) {
        var copy = new Copy(this);
        change.accept(copy);
        return copy.build();
    }

    /**
     * Every instance copy goes through here: a field added to the record only needs adding to this class's fields,
     * its constructor and {@link #build()} to be carried by all of them.
     */
    private static final class Copy {
        UUID id; String name; ParticipantRole role; boolean online; boolean ready;
        long humanNanos; long joinedAtChallengeNanos; int lifeSequence; int revivalCharges;
        MonsterRole monsterRole;
        long monsterCooldownNanos; int monsterDeploymentSequence;
        Map<MonsterSkill, Long> monsterSkillReadyAtMillis; MonsterWallet wallet;
        long lifeHumanNanos; boolean entering; HumanThreat threat; Map<UUID, Long> huntLocks;
        WitchRecord witch; Sortie sortie; boolean shelterWaived; Trophies trophies;
        PlayerSkin skin; MonsterKills monsterKills; StrongholdPlace stronghold;

        Copy(Participant from) {
            id = from.id; name = from.name; role = from.role; online = from.online; ready = from.ready;
            humanNanos = from.humanNanos; joinedAtChallengeNanos = from.joinedAtChallengeNanos;
            lifeSequence = from.lifeSequence; revivalCharges = from.revivalCharges;
            monsterRole = from.monsterRole;
            monsterCooldownNanos = from.monsterCooldownNanos; monsterDeploymentSequence = from.monsterDeploymentSequence;
            monsterSkillReadyAtMillis = from.monsterSkillReadyAtMillis; wallet = from.wallet;
            lifeHumanNanos = from.lifeHumanNanos; entering = from.entering; threat = from.threat;
            huntLocks = from.huntLocks; witch = from.witch; sortie = from.sortie; shelterWaived = from.shelterWaived;
            trophies = from.trophies; skin = from.skin; monsterKills = from.monsterKills; stronghold = from.stronghold;
        }

        Participant build() {
            return new Participant(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence,
                    revivalCharges, monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                    monsterSkillReadyAtMillis, wallet, lifeHumanNanos, entering, threat, huntLocks, witch, sortie,
                    shelterWaived, trophies, skin, monsterKills, stronghold);
        }
    }
}
