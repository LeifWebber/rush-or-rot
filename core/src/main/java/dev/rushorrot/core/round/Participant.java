package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One player's standing in the round. Build a new one with {@link #joining} or {@link #of}: the canonical constructor
 * is only the validation every participant ends in, and its long positional list is not meant to be called directly.
 */
public record Participant(UUID id, String name, ParticipantRole role, boolean online, boolean ready,
                          long humanNanos, long joinedAtChallengeNanos, int lifeSequence,
                          int revivalCharges,
                          MonsterRole monsterRole,
                          long monsterCooldownNanos, int monsterDeploymentSequence,
                          MonsterWallet wallet,
                          long lifeHumanNanos, boolean entering, HumanThreat threat, Map<UUID, Long> huntLocks,
                          MerchantRecord merchant, Sortie sortie, boolean shelterWaived, Trophies trophies,
                          PlayerSkin skin, MonsterKills monsterKills, Deeds deeds) {
    public Participant {
        Objects.requireNonNull(monsterKills); Objects.requireNonNull(deeds);
        Objects.requireNonNull(threat); Objects.requireNonNull(merchant); Objects.requireNonNull(sortie);
        Objects.requireNonNull(trophies);
        Objects.requireNonNull(wallet); Objects.requireNonNull(role);
        // A coin fund never waits beside a revival totem (docs/plan/复生补给解锁与商人对话.md 4.1): however the totem came
        // (a kill, a totem forced out or picked up, the witch's trade, an administrator), the fund enters the wallet in
        // the same change. starterFundSettled tells the platform it happened.
        if (revivalCharges > 0 && wallet.dues().starterCoins() > 0) wallet = wallet.claim(Claim.STARTER_FUND);
        // Only a monster out hunting knows its quarry; a paused body in the camp keeps none.
        if (role != ParticipantRole.MONSTER_DEPLOYED) sortie = Sortie.NONE;
        // A camp monster leaves only onto a chosen human, so a deployed one always has a quarry.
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

    /** Bounded like the snapshot's participant table: one lock per human at most. */
    public static final int MAX_HUNT_LOCKS = 10_000;

    /** A player first seen this round: connected and waiting in the lobby, with nothing yet to their name. */
    public static Participant joining(UUID id, String name) {
        return of(id, name, d -> d.online = true);
    }

    /**
     * A participant built from {@link Draft}'s defaults, offline in the lobby and never admitted, with {@code fields}
     * setting only what differs. Snapshot decoding, administrative edits and test fixtures start here.
     */
    public static Participant of(UUID id, String name, Consumer<Draft> fields) {
        var draft = new Draft(id, name);
        fields.accept(draft);
        return draft.build();
    }

    public boolean revivalEntitled() { return revivalCharges > 0; }

    /**
     * One revival totem bought from the witch: one coin for one charge, and her totem spending starts over. The coin is
     * not spending, so it is paid around {@link #withWallet}.
     */
    Participant tradeTotem() {
        var paid = wallet.tradeTotem();
        var record = merchant.totemBought();
        return addRevivalCharges(1).copy(c -> { c.wallet = paid; c.merchant = record; });
    }

    /**
     * The coin fund that entered {@code after}'s wallet by itself, because the player came by a revival totem before
     * claiming it at the witch ({@link MonsterWallet.Dues#starterCoins}); 0 when the change did nothing of the kind. A
     * claim at the witch is never reported here: it leaves the player without a totem.
     */
    public static int starterFundSettled(Participant before, Participant after) {
        Objects.requireNonNull(before); Objects.requireNonNull(after);
        int owed = before.wallet.dues().starterCoins();
        return owed > 0 && before.id.equals(after.id) && before.lifeSequence == after.lifeSequence
                && after.role.isMonster() && after.revivalEntitled() && after.wallet.dues().starterCoins() == 0 ? owed : 0;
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

    /**
     * This participant holding {@code value}. Whatever the new wallet counts as spent beyond the old one
     * ({@link MonsterWallet.Dues#spent}) also counts toward the witch's totem trade ({@link MerchantRecord#totemSpend}),
     * which outlives the wallet: the two are always raised together, by the same coins.
     */
    Participant withWallet(MonsterWallet value) {
        int spent = value.dues().spent() - wallet.dues().spent();
        return copy(c -> { c.wallet = value; if (spent > 0) c.merchant = merchant.spent(spent); });
    }

    /** Preserve participation history; this generation grants no further life or monster actions. */
    public Participant exitCompetition(ParticipantRole destination) {
        if (!destination.isExcluded()) throw new IllegalArgumentException("退出身份必须为主动退出或取消资格");
        // Deliberately not a copy(): only the history survives, so any field added later is cleared on exit.
        boolean connected = connected();
        return of(id, name, d -> {
            d.role = destination; d.online = connected; d.humanNanos = humanNanos;
            d.joinedAtChallengeNanos = joinedAtChallengeNanos; d.lifeSequence = lifeSequence;
            d.monsterRole = monsterRole; d.monsterDeploymentSequence = monsterDeploymentSequence;
        }).withRecordOf(this);
    }

    /**
     * This fallen human as a fresh camp monster: the round's history, the remaining revival charges and the merchants'
     * memory go with it; everything that belonged to the human life is left behind.
     */
    Participant fallToMonster(long cooldown, MonsterWallet startingWallet) {
        // Deliberately not a copy(), like exitCompetition: any field added later starts over in the camp.
        return of(id, name, d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = online; d.humanNanos = humanNanos;
            d.joinedAtChallengeNanos = joinedAtChallengeNanos; d.lifeSequence = lifeSequence;
            d.revivalCharges = revivalCharges; d.monsterCooldownNanos = cooldown;
            d.monsterDeploymentSequence = monsterDeploymentSequence; d.wallet = startingWallet; d.merchant = merchant;
        }).withRecordOf(this);
    }

    /**
     * The skin, the kill tally and the round's deeds (本轮事迹) that the round's records keep, carried over to a
     * participant rebuilt for a new identity.
     */
    Participant withRecordOf(Participant from) {
        return copy(c -> { c.skin = from.skin; c.monsterKills = from.monsterKills; c.deeds = from.deeds; });
    }

    Participant withDeeds(Deeds value) { return copy(c -> c.deeds = value); }

    /** The skin seen as this participant entered; an unknown one never forgets a skin already seen. */
    Participant withSkinSeen(PlayerSkin value) { return value == null ? this : copy(c -> c.skin = value); }

    /** One more human killed while a monster, at {@code challengeNanos}. */
    Participant creditMonsterKill(long challengeNanos) { return copy(c -> c.monsterKills = monsterKills.plus(challengeNanos)); }

    Participant withMonsterKills(MonsterKills value) { return copy(c -> c.monsterKills = value); }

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
        var record = supplies.isEmpty() ? merchant : merchant.supplied(life, supplies);
        return copy(c -> {
            c.role = ParticipantRole.HUMAN_ACTIVE; c.online = false; c.ready = false;
            c.lifeSequence = life; c.revivalCharges = revivalCharges - 1;
            // A revived human starts a new life with no survival time; coins, emeralds, what the merchants still owe,
            // other paid goods and hunt locks never outlive the monster.
            c.monsterCooldownNanos = 0; c.wallet = MonsterWallet.EMPTY; c.lifeHumanNanos = 0;
            c.entering = online; c.huntLocks = Map.of(); c.merchant = record;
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

    Participant withMerchant(MerchantRecord value) { return copy(c -> c.merchant = value); }

    Participant withHuntLocks(Map<UUID, Long> locks) { return copy(c -> c.huntLocks = locks); }

    /** This sortie's reserve arrows (备箭), while it is out with a bow that stocks them. */
    public Optional<Sortie.Reserve> arrowReserve() { return sortie.reserve(); }

    /** Runs {@code change} against a draft of every field, then builds the result through the canonical constructor. */
    private Participant copy(Consumer<Draft> change) {
        var draft = new Draft(this);
        change.accept(draft);
        return draft.build();
    }

    /**
     * Every field of a participant, mutable, for {@link #of} and every instance copy. A field added to the record
     * needs adding here (with its default), to the copying constructor and to {@link #build()}, and nowhere else.
     * Whatever a draft holds, {@link #build()} validates it through the canonical constructor.
     */
    public static final class Draft {
        public UUID id; public String name;
        public ParticipantRole role = ParticipantRole.LOBBY; public boolean online; public boolean ready;
        public long humanNanos; public long joinedAtChallengeNanos = -1; public int lifeSequence;
        public int revivalCharges;
        public MonsterRole monsterRole = MonsterRole.DEFAULT;
        public long monsterCooldownNanos; public int monsterDeploymentSequence;
        public MonsterWallet wallet = MonsterWallet.EMPTY;
        public long lifeHumanNanos; public boolean entering;
        public HumanThreat threat = HumanThreat.NONE; public Map<UUID, Long> huntLocks = Map.of();
        public MerchantRecord merchant = MerchantRecord.NONE; public Sortie sortie = Sortie.NONE;
        public boolean shelterWaived; public Trophies trophies = Trophies.NONE;
        public PlayerSkin skin; public MonsterKills monsterKills = MonsterKills.NONE; public Deeds deeds = Deeds.NONE;

        private Draft(UUID id, String name) {
            this.id = id; this.name = name;
        }

        private Draft(Participant from) {
            id = from.id; name = from.name; role = from.role; online = from.online; ready = from.ready;
            humanNanos = from.humanNanos; joinedAtChallengeNanos = from.joinedAtChallengeNanos;
            lifeSequence = from.lifeSequence; revivalCharges = from.revivalCharges;
            monsterRole = from.monsterRole;
            monsterCooldownNanos = from.monsterCooldownNanos; monsterDeploymentSequence = from.monsterDeploymentSequence;
            wallet = from.wallet;
            lifeHumanNanos = from.lifeHumanNanos; entering = from.entering; threat = from.threat;
            huntLocks = from.huntLocks; merchant = from.merchant; sortie = from.sortie; shelterWaived = from.shelterWaived;
            trophies = from.trophies; skin = from.skin; monsterKills = from.monsterKills; deeds = from.deeds;
        }

        private Participant build() {
            return new Participant(id, name, role, online, ready, humanNanos, joinedAtChallengeNanos, lifeSequence,
                    revivalCharges, monsterRole, monsterCooldownNanos, monsterDeploymentSequence,
                    wallet, lifeHumanNanos, entering, threat, huntLocks, merchant, sortie,
                    shelterWaived, trophies, skin, monsterKills, deeds);
        }
    }
}
