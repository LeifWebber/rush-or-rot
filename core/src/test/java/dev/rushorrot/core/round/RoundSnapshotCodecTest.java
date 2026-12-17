package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoundSnapshotCodecTest {
    private static final UUID ROUND = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID VICTIM = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID KILLER = UUID.fromString("00000000-0000-0000-0000-000000000005");

    /**
     * scripts/server-restart.py reads this prefix without the codec. When this fails, the layout changed: bump
     * {@link RoundSnapshotCodec#SCHEMA} and update read_snapshot_header there.
     */
    @Test void identityAndTimingPrefixKeepsTheLayoutThatScriptsRead() throws Exception {
        var expected = new ByteArrayOutputStream();
        var out = new DataOutputStream(expected);
        out.writeInt(0x48525331); out.writeInt(RoundSnapshotCodec.SCHEMA);
        uuid(out, ROUND); out.writeLong(3); out.writeLong(-12345); out.writeLong(14);
        text(out, "HARD"); text(out, "RUNNING"); text(out, "SERVER_STOPPED");
        out.writeLong(13_000_000_000L); out.writeLong(77); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(0); // The participant count follows directly.
        byte[] encoded = RoundSnapshotCodec.encode(new RoundSnapshot(ROUND, 3, -12345, 14, RulesConfig.defaults(),
                RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 13_000_000_000L, 77, Map.of(), true, false, null));
        assertArrayEquals(expected.toByteArray(), Arrays.copyOf(encoded, expected.size()));
    }

    @Test void onlyTheCurrentSchemaIsRead() {
        var snapshot = withTotems(Map.of());
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(bytes).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        for (int schema : new int[] {RoundSnapshotCodec.SCHEMA - 1, RoundSnapshotCodec.SCHEMA + 1}) {
            byte[] other = bytes.clone();
            ByteBuffer.wrap(other).putInt(4, schema);
            // Told apart from damage: a start-up moves an old save aside instead of stopping on it.
            var error = assertThrows(UnsupportedSnapshotSchemaException.class, () -> RoundSnapshotCodec.decode(other), String.valueOf(schema));
            assertEquals(schema, error.stored());
            assertEquals(RoundSnapshotCodec.SCHEMA, error.supported());
        }
    }

    @Test void defaultRulesRoundTripAtEveryDifficulty() {
        for (var difficulty : Difficulty.values()) {
            var snapshot = new RoundSnapshot(ROUND, 1, 1, 0, RulesConfig.defaults().withDifficulty(difficulty), RoundPhase.RUNNING,
                    PauseReason.NONE, 0, 0, Map.of(), true, false, null);
            assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot)), difficulty.name());
        }
    }

    @Test void variantRulesRoundTripOntoTheSameBase() {
        var base = RulesConfig.defaults().with(Map.of("zombie.maxHealth", 30.0, TotemExpiry.EXPIRE_KEY, 1_000.0));
        for (var difficulty : Difficulty.values()) {
            var snapshot = new RoundSnapshot(ROUND, 1, 1, 0, base.withDifficulty(difficulty), RoundPhase.RUNNING,
                    PauseReason.NONE, 0, 0, Map.of(), true, false, null);
            assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot), base), difficulty.name());
        }
    }

    /** Only the difficulty is saved: every other value comes from the base the snapshot is decoded onto. */
    @Test void tuningValuesAreNotSaved() {
        var variant = RulesConfig.defaults().with("zombie.maxHealth", 30.0).withDifficulty(Difficulty.EASY);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 0, variant, RoundPhase.RUNNING,
                PauseReason.NONE, 0, 0, Map.of(), true, false, null);
        var read = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot));
        assertEquals(RulesConfig.defaults().withDifficulty(Difficulty.EASY), read.rules());
        assertEquals(20, read.rules().value("zombie.maxHealth"));
    }

    @Test void trailingDataAndNegativeRemainingTimeAreRejected() {
        var rules = RulesConfig.defaults();
        byte[] bytes = RoundSnapshotCodec.encode(new RoundSnapshot(ROUND, 1, 1, 7, rules, RoundPhase.CELEBRATING, PauseReason.SETTLED,
                123, 77, Map.of(), true, false, new RoundResult(RoundResult.Kind.COMPLETED, null, "finish")));
        byte[] trailing = Arrays.copyOf(bytes, bytes.length + 1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(trailing));
        int remainingAt = 4 + 4 + 16 + 8 + 8 + 8 + (4 + rules.difficulty().name().getBytes(StandardCharsets.UTF_8).length)
                + (4 + "CELEBRATING".length()) + (4 + "SETTLED".length()) + 8;
        assertEquals(77, ByteBuffer.wrap(bytes).getLong(remainingAt));
        ByteBuffer.wrap(bytes).putLong(remainingAt, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void negativeRevivalCreditsAreRejected() {
        var player = Participant.of(ACTIVE, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.revivalCharges = 123456789;
        });
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.NONE, 0, 0, Map.of(ACTIVE, player), true, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(123456789, RoundSnapshotCodec.decode(bytes).participants().get(ACTIVE).revivalCharges());
        var buffer = ByteBuffer.wrap(bytes);
        boolean corrupted = false;
        for (int i = 8; i <= bytes.length - 4; i++) if (buffer.getInt(i) == 123456789) {
            buffer.putInt(i, -1); corrupted = true; break;
        }
        assertTrue(corrupted);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    private static RoundSnapshot withTotems(Map<UUID, LooseTotem> totems) {
        return withTotems(totems, MonsterWallet.EMPTY);
    }

    private static RoundSnapshot withTotems(Map<UUID, LooseTotem> totems, MonsterWallet wallet) {
        var victim = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2;
        }).withWallet(wallet);
        var killer = Participant.of(KILLER, "Killer", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        return new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, victim, KILLER, killer), false, false, null, totems);
    }

    @Test void sortieInvestmentAndKeyPricesRoundTrip() {
        var piece = new MonsterWallet.GearPiece(0, MonsterWallet.GearSlot.HEAD, java.util.Set.of(MonsterRole.ZOMBIE), "helmet", 3,
                MonsterWallet.GearState.WORN);
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(piece), List.of(), 1, Map.of(),
                "parked-body", 0, CreeperTicket.NONE, 12_345, 0);
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(withTotems(Map.of(), wallet))).participants().get(VICTIM).wallet();
        assertEquals(wallet, decoded);
        assertEquals(12_345, decoded.sortieInvestment());
        assertEquals(3, decoded.gear().getFirst().paid());
    }

    @Test void everyCreeperTicketGradeRoundTrips() {
        for (var ticket : CreeperTicket.values()) {
            var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(),
                    "parked-body", 0, ticket, 5_000, 0);
            var snapshot = withTotems(Map.of(), wallet);
            byte[] bytes = RoundSnapshotCodec.encode(snapshot);
            assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
            assertEquals(ticket, RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).wallet().creeperTicket());
        }
    }

    @Test void emeraldsTheWitchsStockAndPlacedTotemsRoundTrip() {
        var rules = RulesConfig.defaults();
        var wallet = MonsterWallet.EMPTY.credit(80).creditEmeralds(100).chooseRole().unlockCreeper(35)
                .buy(rules, MonsterRole.CREEPER, ShopOffer.POISON, 8);
        assertEquals(100, wallet.emeralds(), "Spending gives no emerald back by itself");
        assertEquals(43, wallet.dues().spent());
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        totems.put(new UUID(1, 0), byKiller(2, 800_000));
        totems.put(new UUID(2, 0), byKiller(1, 100).attendedAt(500_000));
        var current = withStock(withTotems(totems, wallet), 3);
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(current));
        assertEquals(current, decoded);
        assertEquals(3, decoded.witchTotemStock());
        assertEquals(100, decoded.participants().get(VICTIM).wallet().emeralds());
        assertEquals(43, decoded.participants().get(VICTIM).wallet().dues().spent());
    }

    private static RoundSnapshot withStock(RoundSnapshot base, int stock) {
        return new RoundSnapshot(base.roundId(), base.sequence(), base.seed(), base.version(), base.rules(), base.phase(),
                base.pauseReason(), base.challengeNanos(), base.remainingPhaseNanos(), base.participants(), base.cleanShutdown(),
                base.timingUncertain(), base.result(), base.looseTotems(), base.adminPaused(), stock);
    }

    /** The End portal section of a round that knows none: no occupancy flag set, then empty counts of occupants, of those awaited back and of portals. */
    static final int END_PORTALS = 1 + 4 + 4 + 4;

    /** The nether fortress section of a round that knows none: empty counts of fortresses and of broken spawners. */
    static final int NETHER_FORTRESSES = 4 + 4;

    /** The heads of a round where nobody owns one: an empty skin count, then each participant's flag that it owns none. */
    static int headsTail(RoundSnapshot snapshot) { return 4 + snapshot.participants().size(); }

    /**
     * What follows the last participant's record in a round with no result, no loose totem, no End portal and no head:
     * the result flag, the administrator's pause, the witch's stock, the loose totem count, the join order, the nether
     * fortresses, the End portals and the heads.
     */
    static int roundTail(RoundSnapshot snapshot) {
        return 1 + 1 + 4 + 4 + (4 + 16 * snapshot.joinOrder().size()) + NETHER_FORTRESSES + END_PORTALS + headsTail(snapshot);
    }

    /**
     * A participant record's optional parts, in order: threat, hunt locks, witch record, sortie, the shelter waiver
     * (a plain flag), skin, monster kill tally and stronghold. What follows each of them when every later one is absent:
     * one byte per part.
     */
    static final int OPTIONAL_PARTS = 8;
    static final int AFTER_THREAT = 7, AFTER_HUNT_LOCKS = 6, AFTER_WITCH = 5, AFTER_SORTIE = 4;

    @Test void aSeenGuideRoundTripsAndAnEmptyWitchRecordIsRejected() {
        var guide = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2;
        }).withMerchant(MerchantRecord.NONE.with(MerchantRecord.Memo.WITCH_GUIDE));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, guide), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertTrue(decoded.participants().get(VICTIM).merchant().witchGuideSeen(), "The seen guide alone is remembered");

        // The record is three talk flags, the totem spending, the supply life, the landed flag and an empty supply count,
        // last in the participant: clearing the flag leaves a record flagged present that holds nothing.
        int seenAt = bytes.length - roundTail(snapshot) - AFTER_WITCH - (1 + 1 + 1 + 4 + 4 + 1 + 4);
        assertEquals(1, bytes[seenAt]);
        byte[] corrupt = bytes.clone();
        corrupt[seenAt] = 0;
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt),
                "A witch record flagged present that holds nothing is corrupt");
    }

    /** A gear piece's state byte, read from {@code in} and rewritten to {@code out}. */
    private interface WalletByte { void rewrite(ByteBuffer in, ByteArrayOutputStream out); }

    private static final WalletByte KEEP = (in, out) -> copy(in, out, 1);

    /** {@code from} with each gear piece's state byte rewritten. */
    private static byte[] rewriteWallets(byte[] from, WalletByte gearState) {
        var in = ByteBuffer.wrap(from);
        var out = new ByteArrayOutputStream();
        copy(in, out, 4 + 4 + 16 + 8 + 8 + 8);
        for (int i = 0; i < 3; i++) copyText(in, out); // Rules, phase, pause reason.
        copy(in, out, 8 + 8 + 1 + 1);
        for (int participants = copyInt(in, out); participants > 0; participants--) {
            copy(in, out, 16); copyText(in, out); copyText(in, out);
            copy(in, out, 1 + 1 + 8 + 8 + 4 + 4);
            copyText(in, out); // The monster role.
            copy(in, out, 8 + 4);
            copy(in, out, 4 + 1 + 4);
            // Bought, order, active and stored goods.
            for (int map = 0; map < 4; map++) for (int n = copyInt(in, out); n > 0; n--) { copyText(in, out); copy(in, out, 4); }
            for (int list = 0; list < 2; list++) for (int n = copyInt(in, out); n > 0; n--) {
                copy(in, out, 4); copyText(in, out); copy(in, out, 4); copyText(in, out); copy(in, out, 4);
                gearState.rewrite(in, out);
            }
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4); // Damage credits.
            copyText(in, out); // The parked body.
            copy(in, out, 1 + 8 + 4 + 4); // Ticket, investment, emeralds, parked gear.
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4); // Gathered hits.
            copy(in, out, 1 + 4 + 4 + 4 + 4); // What the merchants owe.
            copy(in, out, 8); // The life's human time.
            for (int part = 0; part < OPTIONAL_PARTS; part++) {
                assertEquals(0, in.get(in.position()), "The rewrite walks participants with no optional part");
                copy(in, out, 1);
            }
        }
        copy(in, out, in.remaining());
        return out.toByteArray();
    }

    /** {@code wallet} with {@code dues}, every other field kept. */
    static MonsterWallet withDues(MonsterWallet w, MonsterWallet.Dues dues) {
        return new MonsterWallet(w.coins(), w.roleChosen(), w.bought(), w.order(), w.active(), w.gear(), w.activeGear(),
                w.nextGearSerial(), w.sortieDamage(), w.parked(), w.parkedGear(), w.creeperTicket(), w.sortieInvestment(),
                w.emeralds(), w.sortieGather(), w.stored(), dues);
    }

    @Test void merchantDuesRoundTripAndRejectCorruption() {
        // Nothing spent, so the participant keeps no merchant record for the rewrite to step over.
        var wallet = withDues(MonsterWallet.EMPTY.credit(3), new MonsterWallet.Dues(5, 80, 128, 0, 0));
        var snapshot = withTotems(Map.of(), wallet);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, rewriteWallets(bytes, KEEP), "The rewrite walks the dues too");
        // A rebate claimed beyond what the spending earns: the dues are the stars, then four ints.
        var corrupt = bytes.clone();
        int at = indexOf(corrupt, new byte[] {5, 0, 0, 0, 80, 0, 0, 0, (byte) 128, 0, 0, 0, 0, 0, 0, 0, 0});
        ByteBuffer.wrap(corrupt).putInt(at + 13, 1);
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt));
        assertInstanceOf(java.io.IOException.class, error.getCause());
        // A coin fund still owed beside a revival totem: no participant is ever written so, and decoding must not pay
        // it out unasked. The charges follow the role, two flags, two longs and the life.
        var funded = bytes.clone();
        int chargesAt = indexOf(funded, "MONSTER_LOBBY".getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "MONSTER_LOBBY".length() + 2 + 16 + 4;
        assertEquals(0, ByteBuffer.wrap(funded).getInt(chargesAt));
        ByteBuffer.wrap(funded).putInt(chargesAt, 1);
        var paid = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(funded));
        assertInstanceOf(java.io.IOException.class, paid.getCause());
    }

    private static int indexOf(byte[] bytes, byte[] part) {
        outer:
        for (int i = 0; i + part.length <= bytes.length; i++) {
            for (int j = 0; j < part.length; j++) if (bytes[i + j] != part[j]) continue outer;
            return i;
        }
        throw new AssertionError("Not found");
    }

    private static MonsterWallet.GearPiece piece(int serial, MonsterWallet.GearSlot slot, MonsterWallet.GearState state) {
        return new MonsterWallet.GearPiece(serial, slot, java.util.Set.of(MonsterRole.ZOMBIE), "item" + serial, 3, state);
    }

    @Test void wornAndCarriedGearRoundTrips() {
        var worn = MonsterWallet.GearState.WORN; var carried = MonsterWallet.GearState.CARRIED;
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, carried), piece(1, MonsterWallet.GearSlot.HEAD, worn),
                piece(2, MonsterWallet.GearSlot.MAINHAND, carried), piece(3, MonsterWallet.GearSlot.FEET, carried)),
                List.of(piece(4, MonsterWallet.GearSlot.CHEST, worn), piece(5, MonsterWallet.GearSlot.LEGS, carried)), 6, Map.of());
        var snapshot = withTotems(Map.of(), wallet);
        assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot)));
    }

    @Test void anUnknownOrImpossibleGearStateIsRejected() {
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.STORED),
                piece(1, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.WORN),
                piece(2, MonsterWallet.GearSlot.MAINHAND, MonsterWallet.GearState.STORED)), List.of(), 3, Map.of());
        var snapshot = withTotems(Map.of(), wallet);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, rewriteWallets(bytes, KEEP), "The rewrite walks the current layout");
        for (byte bad : new byte[] {3, -1}) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> RoundSnapshotCodec.decode(rewriteWallets(bytes, (in, out) -> { in.get(); out.write(bad); })));
            assertInstanceOf(java.io.IOException.class, error.getCause(), "a decoding error, not a stray exception");
        }
        // The weapon (the last piece) recorded as worn.
        var count = new int[1];
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(rewriteWallets(bytes, (in, out) -> {
            byte state = in.get();
            out.write(++count[0] == 3 ? 0 : state); // 0 is the stored code of WORN.
        })));
        assertInstanceOf(java.io.IOException.class, error.getCause());
    }

    @Test void goodsInTheLockerRoundTripApartFromTheBackpack() {
        var stored = Map.of(ShopOffer.ADULT_EGG, 2, ShopOffer.TRIAL_KEY, 3);
        var wallet = new MonsterWallet(15, true, Map.of(ShopOffer.ADULT_EGG, 3, ShopOffer.TRIAL_KEY, 3),
                Map.of(ShopOffer.ADULT_EGG, 1), Map.of(), List.of(piece(0, MonsterWallet.GearSlot.HEAD,
                MonsterWallet.GearState.STORED)), List.of(), 1, Map.of(), "", 0, CreeperTicket.NONE, 0, 4, Map.of(), stored);
        var snapshot = withTotems(Map.of(), wallet);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, rewriteWallets(bytes, KEEP), "The rewrite walks the stored goods too");
        var decoded = RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).wallet();
        assertEquals(stored, decoded.stored());
        assertEquals(1, decoded.ordered(ShopOffer.ADULT_EGG));
    }

    @Test void theGearAParkedBodySetOutWithRoundTrips() {
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.WORN)), List.of(), 9, Map.of(),
                "parked-body", 7, CreeperTicket.NONE, 0, 0);
        var snapshot = withTotems(Map.of(), wallet);
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot));
        assertEquals(snapshot, decoded);
        assertEquals(7, decoded.participants().get(VICTIM).wallet().parkedGear());
    }

    @Test void bowUpgradesAndGatheringRoundTrip() {
        var topped = Map.of(ShopOffer.ARMS_ASSAULT, 4, ShopOffer.ARMS_STEADY, 4, ShopOffer.ARMS_HEAVY, 4);
        var gathered = Map.of(KILLER, new MonsterWallet.DamageCredit(3_000, 4_500, 4));
        var wallet = new MonsterWallet(15, true, topped, Map.of(), Map.of(), List.of(), List.of(), 0,
                Map.of(KILLER, new MonsterWallet.DamageCredit(2_000, 2_000, 2)), "", 0, CreeperTicket.NONE, 0, 0, gathered);
        var snapshot = withTotems(Map.of(), wallet);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        var decoded = RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).wallet();
        assertEquals(new BowArms(5, 5, 5), decoded.bowArms());
        assertEquals(java.util.Set.of(BowSkill.values()), decoded.bowArms().skills(), "the skills follow from the levels alone");
        assertEquals(gathered, decoded.sortieGather());
    }

    @Test void sortiesRoundTripAndOnlyAMonsterOutHuntingKnowsItsQuarry() {
        var hunter = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterDeploymentSequence = 1;
        }).deployedOn(Sortie.onto(KILLER));
        var killer = Participant.of(KILLER, "Killer", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, hunter, KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(new Sortie(java.util.Optional.of(KILLER), true, java.util.Optional.empty()), RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).sortie());
        // Give the human, the last participant, a landed sortie onto quarry 0:3 instead: a human is never on a hunt.
        int flagAt = bytes.length - roundTail(snapshot) - AFTER_SORTIE - 1;
        assertEquals(0, bytes[flagAt]);
        byte[] sortie = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 3, 0, 0, 0};
        byte[] human = new byte[bytes.length + sortie.length];
        System.arraycopy(bytes, 0, human, 0, flagAt + 1);
        human[flagAt] = 1;
        System.arraycopy(sortie, 0, human, flagAt + 1, sortie.length);
        System.arraycopy(bytes, flagAt + 1, human, flagAt + 1 + sortie.length, bytes.length - flagAt - 1);
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(human));
        assertEquals("Sortie the participant cannot hold", error.getCause().getMessage());
    }

    @Test void aDeployedMonsterWithoutAQuarryIsRejected() throws Exception {
        // No encoder writes one: write a camp monster with no sortie, then relabel it as out.
        var camper = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterDeploymentSequence = 1;
        });
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, camper), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        var lobby = new ByteArrayOutputStream(); text(new DataOutputStream(lobby), ParticipantRole.MONSTER_LOBBY.name());
        var deployed = new ByteArrayOutputStream(); text(new DataOutputStream(deployed), ParticipantRole.MONSTER_DEPLOYED.name());
        byte[] relabelled = replaceOnce(bytes, lobby.toByteArray(), deployed.toByteArray());
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(relabelled));
        assertEquals("A deployed monster must hunt a quarry", error.getCause().getMessage(),
                "The failure names the constraint the participant broke");
    }

    private static byte[] replaceOnce(byte[] bytes, byte[] from, byte[] to) {
        int at = -1;
        for (int i = 0; i + from.length <= bytes.length; i++) {
            if (Arrays.equals(bytes, i, i + from.length, from, 0, from.length)) {
                assertEquals(-1, at, "the bytes to replace occur once");
                at = i;
            }
        }
        assertTrue(at >= 0, "the bytes to replace occur");
        var out = new ByteArrayOutputStream();
        out.write(bytes, 0, at); out.write(to, 0, to.length); out.write(bytes, at + from.length, bytes.length - at - from.length);
        return out.toByteArray();
    }

    @Test void theStarsAQuarryFellWithRoundTripAndRejectCorruption() {
        var hunter = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 1;
        })
                .deployedOn(new Sortie(java.util.Optional.of(KILLER), false, java.util.Optional.empty(), java.util.Optional.of(4)));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, hunter), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(java.util.Optional.of(4), RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).sortie().quarryFell());
        // The fall's stars end the sortie: six stars are no row of the table, and none is no star at all.
        int starsAt = bytes.length - roundTail(snapshot) - AFTER_SORTIE - 4;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes, starsAt, 4).getInt());
        for (byte stars : new byte[] {0, 6}) {
            byte[] corrupt = bytes.clone();
            corrupt[starsAt + 3] = stars;
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt));
        }
    }

    @Test void aSkeletonsReserveArrowsRoundTripAndRejectCorruption() {
        var reserve = new Sortie.Reserve(new ArrowReserve(2, 1_234_567L), 4);
        var hunter = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 1;
        })
                .deployedOn(new Sortie(java.util.Optional.of(KILLER), false, java.util.Optional.of(reserve)));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, hunter), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(java.util.Optional.of(reserve), RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).arrowReserve());
        // The reserve's stars come just before the absent quarry's fall: six stars are no row of the table.
        int starsAt = bytes.length - roundTail(snapshot) - AFTER_SORTIE - 1 - 4;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes, starsAt, 4).getInt());
        byte[] corrupt = bytes.clone();
        corrupt[starsAt + 3] = 6;
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt));
        // The arrows come before the moment: more than the highest cap is no stock any table made.
        int arrowsAt = starsAt - 8 - 4;
        assertEquals(2, java.nio.ByteBuffer.wrap(bytes, arrowsAt, 4).getInt());
        for (int arrows : new int[] {HuntPressure.MAX_RESERVE_ARROWS + 1, Integer.MAX_VALUE}) {
            byte[] tooMany = bytes.clone();
            java.nio.ByteBuffer.wrap(tooMany, arrowsAt, 4).putInt(arrows);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(tooMany), String.valueOf(arrows));
        }
        byte[] most = bytes.clone();
        java.nio.ByteBuffer.wrap(most, arrowsAt, 4).putInt(HuntPressure.MAX_RESERVE_ARROWS);
        assertEquals(HuntPressure.MAX_RESERVE_ARROWS, RoundSnapshotCodec.decode(most).participants().get(VICTIM)
                .arrowReserve().orElseThrow().stock().arrows(), "Seven above a lower cap are kept");
    }

    @Test void witchRecordsRoundTripAndRejectCorruption() {
        var record = MerchantRecord.NONE.with(MerchantRecord.Memo.WITCH_GUIDE).supplied(2, Map.of(ShopOffer.BONUS_CHEST, 1, ShopOffer.BREAD, 2)).withLanded();
        var killer = Participant.of(KILLER, "Killer", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2;
        }).withMerchant(record);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(record, RoundSnapshotCodec.decode(bytes).participants().get(KILLER).merchant());
        // The record ends with the supply count and the supplies.
        int countAt = bytes.length - roundTail(snapshot) - AFTER_WITCH
                - ((4 + "bonusChest".length() + 4) + (4 + "bread".length() + 4)) - 4;
        assertEquals(2, ByteBuffer.wrap(bytes).getInt(countAt));
        for (int count : new int[] {-1, ShopOffer.values().length + 1}) {
            byte[] corrupt = bytes.clone();
            ByteBuffer.wrap(corrupt).putInt(countAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        // More of one supply than any rules sell: the revival would hand each out as its own stacks.
        int breadAt = indexOf(bytes, "bread".getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "bread".length();
        assertEquals(2, ByteBuffer.wrap(bytes).getInt(breadAt));
        byte[] most = bytes.clone(), tooMany = bytes.clone();
        ByteBuffer.wrap(most).putInt(breadAt, RulesConfig.MAX_OFFER_LIMIT);
        assertEquals(RulesConfig.MAX_OFFER_LIMIT, RoundSnapshotCodec.decode(most).participants().get(KILLER).merchant().count(2, ShopOffer.BREAD));
        ByteBuffer.wrap(tooMany).putInt(breadAt, RulesConfig.MAX_OFFER_LIMIT + 1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(tooMany));
        // The same bound on the paid order the revival turns into the record; sortie goods are not held to it.
        var w = MonsterWallet.EMPTY;
        java.util.function.Function<Map<ShopOffer, Integer>, MonsterWallet> ordering = order -> new MonsterWallet(w.coins(),
                w.roleChosen(), w.bought(), order, w.active(), w.gear(), w.activeGear(), w.nextGearSerial(), w.sortieDamage(),
                w.parked(), w.parkedGear(), w.creeperTicket(), w.sortieInvestment(), w.emeralds(), w.sortieGather(), w.stored(), w.dues());
        assertEquals(RulesConfig.MAX_OFFER_LIMIT, ordering.apply(Map.of(ShopOffer.BED, RulesConfig.MAX_OFFER_LIMIT)).order().get(ShopOffer.BED));
        assertThrows(IllegalArgumentException.class, () -> ordering.apply(Map.of(ShopOffer.BED, RulesConfig.MAX_OFFER_LIMIT + 1)));
        assertEquals(RulesConfig.MAX_KEY_LIMIT, ordering.apply(Map.of(ShopOffer.TRIAL_KEY, RulesConfig.MAX_KEY_LIMIT)).order().get(ShopOffer.TRIAL_KEY));
        // Supplies with no life they belong to.
        int lifeAt = countAt - 1 - 4;
        assertEquals(2, ByteBuffer.wrap(bytes).getInt(lifeAt));
        ByteBuffer.wrap(bytes).putInt(lifeAt, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void deedsRoundTripAndRejectCorruption() {
        var fortress = new StructurePlace(-120, 70, 340);
        var deeds = Deeds.NONE.with(Deeds.Note.of(Deed.STONE_AGE)).with(Deeds.Note.reached(Deed.NETHER_FORTRESS, fortress));
        var finder = Participant.of(KILLER, "Killer", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.deeds = deeds;
        });
        var other = Participant.of(VICTIM, "Victim", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, finder, VICTIM, other), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(deeds, decoded.participants().get(KILLER).deeds());
        assertEquals(Deeds.NONE, decoded.participants().get(VICTIM).deeds());
        // The finder is the last participant, and the fortress the last part of its record: a flag, then three coordinates.
        int placeAt = bytes.length - roundTail(snapshot) - (4 + 4 + 4);
        assertEquals(1, bytes[placeAt - 1]);
        assertEquals(-120, ByteBuffer.wrap(bytes).getInt(placeAt));
        assertEquals(0, bytes[placeAt - 2], "No stronghold reached");
        byte[] unflagged = bytes.clone();
        unflagged[placeAt - 1] = 0;
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unflagged), "Its coordinates are left unread");
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(Arrays.copyOf(bytes, placeAt + 6)));
        // The one deed's id, "stoneAge", spelt as another.
        int idAt = placeAt - 2 - "stoneAge".length();
        byte[] unknown = bytes.clone();
        unknown[idAt] = 'X';
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unknown), "An unknown deed is refused");
    }

    private static final TotemPlace PLACE = new TotemPlace("minecraft:overworld", 1, -2, 3);

    private static LooseTotem byKiller(int life, long at) {
        return new LooseTotem(VICTIM, life, LooseTotem.Source.HUMAN, java.util.Optional.of(KILLER), at, PLACE);
    }

    /** What follows an entry's time when nobody was near it: the place, and no attendance. */
    private static final int PLACE_FIELDS = 4 + PLACE.dimension().length() + 4 + 4 + 4 + 1;

    /** One registered HUMAN entry: token, victim, life, source text, killer flag, killer, time, place. */
    private static final int HUMAN_ENTRY = 16 + 16 + 4 + (4 + "HUMAN".length()) + 1 + 16 + 8 + PLACE_FIELDS;

    @Test void theLooseTotemRegistryRoundTripsInTokenOrderWithItsSourceAndKiller() {
        var high = new UUID(2, 0);
        var low = new UUID(1, 0);
        var unclaimed = new UUID(3, 0);
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        totems.put(high, byKiller(2, 800_000));
        totems.put(low, byKiller(1, 100));
        totems.put(unclaimed, new LooseTotem(VICTIM, 3, LooseTotem.Source.UNCLAIMED, java.util.Optional.empty(), 900_000,
                new TotemPlace("rush_or_rot:round/the_nether", -400, 31, 7_000)).attendedAt(950_000));
        var snapshot = withTotems(totems);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(List.of(low, high, unclaimed), List.copyOf(decoded.looseTotems().keySet()), "Encoded sorted by token");
        var reordered = new java.util.LinkedHashMap<UUID, LooseTotem>();
        reordered.put(unclaimed, totems.get(unclaimed)); reordered.put(low, totems.get(low)); reordered.put(high, totems.get(high));
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(withTotems(reordered)), "Deterministic regardless of insertion order");
    }

    @Test void huntLocksRoundTripDeterministicallyAndRejectCorruption() {
        var first = new java.util.LinkedHashMap<UUID, Long>();
        first.put(new UUID(9, 0), 5_000L); first.put(KILLER, 45_000_000_000L);
        var reordered = new java.util.LinkedHashMap<UUID, Long>();
        reordered.put(KILLER, 45_000_000_000L); reordered.put(new UUID(9, 0), 5_000L);
        var plain = withTotems(Map.of());
        var locked = withLocks(plain, first);
        byte[] bytes = RoundSnapshotCodec.encode(locked);
        assertEquals(locked, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(withLocks(plain, reordered)), "Deterministic regardless of insertion order");
        int locksEnd = bytes.length - roundTail(locked) - AFTER_HUNT_LOCKS;
        // The last lock's remaining time must stay positive.
        byte[] spent = bytes.clone();
        assertEquals(5_000, ByteBuffer.wrap(spent).getLong(locksEnd - 8));
        ByteBuffer.wrap(spent).putLong(locksEnd - 8, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(spent));
        // No lock at all is written as absent, never as an empty list.
        for (int count : new int[] {0, -1, Participant.MAX_HUNT_LOCKS + 1}) {
            byte[] corrupt = bytes.clone();
            assertEquals(2, ByteBuffer.wrap(corrupt).getInt(locksEnd - 2 * (16 + 8) - 4));
            ByteBuffer.wrap(corrupt).putInt(locksEnd - 2 * (16 + 8) - 4, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
    }

    /** The monster of {@code base} alone, holding {@code locks}: its record is the last. */
    private static RoundSnapshot withLocks(RoundSnapshot base, Map<UUID, Long> locks) {
        var players = Map.of(VICTIM, base.participants().get(VICTIM).withHuntLocks(locks));
        return new RoundSnapshot(ROUND, 1, 1, 3, base.rules(), base.phase(), base.pauseReason(), base.challengeNanos(), 0,
                players, false, false, null, base.looseTotems());
    }

    @Test void threatsRoundTripAndAnEmptyOrCorruptOneIsRejected() {
        var killer = Participant.of(KILLER, "Killer", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        })
                .withThreat(new HumanThreat(1, 1, 0, java.util.Set.of()));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // Life, monster kills, human kill points, locked stars, then the milestone count.
        int threatAt = bytes.length - roundTail(snapshot) - AFTER_THREAT - 5 * 4;
        assertEquals(1, ByteBuffer.wrap(bytes).getInt(threatAt));
        byte[] empty = bytes.clone();
        ByteBuffer.wrap(empty).putInt(threatAt, 0).putInt(threatAt + 4, 0);
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(empty));
        assertInstanceOf(java.io.IOException.class, error.getCause(), "A threat flagged present that holds nothing");
        for (int milestones : new int[] {-1, Bounty.MILESTONES.size() + 1}) {
            byte[] corrupt = bytes.clone();
            ByteBuffer.wrap(corrupt).putInt(threatAt + 16, milestones);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(milestones));
        }
    }

    /** Every part of a participant's record away from its default: what the sparse parts hold must all come back. */
    @Test void aParticipantWithEveryPartSetRoundTrips() {
        var rules = RulesConfig.defaults();
        UUID quarry = new UUID(0, 7), ready = new UUID(0, 8);
        // A totem holder is owed no coin fund; what else the merchants owe goes with it.
        var wallet = withDues(MonsterWallet.EMPTY.credit(80).chooseRole(), new MonsterWallet.Dues(4, 0, 108, 50, 10));
        var hunter = Participant.of(VICTIM, "猎手", d -> {
            d.role = ParticipantRole.MONSTER_DEPLOYED; d.online = true; d.humanNanos = 50_000;
            d.joinedAtChallengeNanos = 1_000; d.lifeSequence = 3; d.revivalCharges = 2;
            d.monsterCooldownNanos = 7_000; d.monsterDeploymentSequence = 4; d.wallet = wallet;
            d.lifeHumanNanos = 20_000;
            d.threat = new HumanThreat(3, 1, 3, java.util.Set.of("minecraft:story/mine_diamond"), 4);
            d.huntLocks = Map.of(quarry, 45_000L, KILLER, 5_000L);
            d.merchant = new MerchantRecord(true, true, true, 173, 0, Map.of(), false)
                    .supplied(3, Map.of(ShopOffer.BREAD, 2)).withLanded();
            d.sortie = Sortie.onto(quarry); d.shelterWaived = true;
            d.trophies = new Trophies(List.of(new Trophy(new UUID(5, 1), quarry, "Quarry", 3, "nether", 400, "墓志铭", "skin")), 2, List.of(new Trophy(new UUID(5, 2), KILLER, "Camper", 1, "end", 300, "e", "skin")));
            d.skin = new PlayerSkin("dmFsdWU=", "c2lnbmF0dXJl"); d.monsterKills = new MonsterKills(2, 800);
            d.deeds = Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(1_204, 27, -660)))
                    .with(Deeds.Note.of(Deed.PIGLIN_BARTER));
        });
        assertNotEquals(HumanThreat.NONE, hunter.threat());
        assertFalse(hunter.huntLocks().isEmpty());
        assertNotEquals(MerchantRecord.NONE, hunter.merchant());
        assertEquals(new Sortie(java.util.Optional.of(quarry), true, java.util.Optional.empty()), hunter.sortie(), "Held as given");
        assertTrue(hunter.shelterWaived());
        assertNotEquals(Trophies.NONE, hunter.trophies());
        assertNotNull(hunter.skin().signature());
        assertNotEquals(MonsterKills.NONE, hunter.monsterKills());
        assertNotEquals(Deeds.NONE, hunter.deeds());
        // A camp monster with a parked body, which keeps no sortie in the camp, a human out on no part, a ready lobby player.
        var camper = Participant.of(KILLER, "Camper", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 1;
        }).withWallet(withDues(MonsterWallet.EMPTY.park("parked-body"), new MonsterWallet.Dues(2, 32, 60, 9, 0)))
                .withSkinSeen(new PlayerSkin("b2ZmbGluZQ==", null));
        assertEquals(Sortie.NONE, camper.sortie());
        var human = Participant.of(quarry, "Quarry", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 10; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var lobby = Participant.of(ready, "Ready", d -> {
            d.online = true; d.ready = true;
        });
        var snapshot = new RoundSnapshot(ROUND, 4, 5, 6, rules, RoundPhase.RUNNING, PauseReason.NONE, 900_000, 0,
                Map.of(VICTIM, hunter, KILLER, camper, quarry, human, ready, lobby), false, false, null,
                Map.of(new UUID(3, 0), byKiller(1, 100)), true, 2);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(hunter, decoded.participants().get(VICTIM));
        assertEquals(camper, decoded.participants().get(KILLER));
        assertEquals(new MonsterWallet.Dues(2, 32, 60, 9, 0), decoded.participants().get(KILLER).wallet().dues());
        assertEquals(173, decoded.participants().get(VICTIM).merchant().totemSpend());
        assertTrue(decoded.adminPaused());
        for (int cut : new int[] {1, bytes.length / 2, bytes.length - 1}) {
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(Arrays.copyOf(bytes, cut)), String.valueOf(cut));
        }
    }

    @Test void corruptRegistryCountsAndDuplicatesAreRejected() {
        var token = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
        var snapshot = withTotems(Map.of(token, byKiller(1, 5)));
        byte[] one = RoundSnapshotCodec.encode(snapshot);
        // The registry is followed by the join order, the nether fortresses, the End portals and the heads.
        int countAt = one.length - headsTail(snapshot) - END_PORTALS - NETHER_FORTRESSES - (4 + 16 * snapshot.joinOrder().size()) - HUMAN_ENTRY - 4;
        assertEquals(1, ByteBuffer.wrap(one).getInt(countAt));
        for (int count : new int[]{-1, LooseTotem.MAX_REGISTERED + 1, 2}) {
            byte[] corrupt = one.clone();
            ByteBuffer.wrap(corrupt).putInt(countAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        // The same token twice.
        byte[] entry = java.util.Arrays.copyOfRange(one, countAt + 4, countAt + 4 + HUMAN_ENTRY);
        byte[] duplicate = new byte[one.length + entry.length];
        System.arraycopy(one, 0, duplicate, 0, countAt + 4 + HUMAN_ENTRY);
        System.arraycopy(entry, 0, duplicate, countAt + 4 + HUMAN_ENTRY, entry.length);
        System.arraycopy(one, countAt + 4 + HUMAN_ENTRY, duplicate, countAt + 4 + 2 * HUMAN_ENTRY, one.length - countAt - 4 - HUMAN_ENTRY);
        ByteBuffer.wrap(duplicate).putInt(countAt, 2);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(duplicate));
        // A negative drop time is not a valid entry either.
        byte[] negative = one.clone();
        ByteBuffer.wrap(negative).putLong(countAt + 4 + HUMAN_ENTRY - PLACE_FIELDS - 8, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(negative));
    }

    @Test void theRegistryBoundIsEnforcedOnConstructionToo() {
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        for (int i = 0; i <= LooseTotem.MAX_REGISTERED; i++) totems.put(new UUID(0, i), byKiller(1, 0));
        assertThrows(IllegalArgumentException.class, () -> withTotems(totems));
    }

    private static void copy(ByteBuffer in, ByteArrayOutputStream out, int length) {
        byte[] bytes = new byte[length];
        in.get(bytes);
        out.writeBytes(bytes);
    }

    private static int copyInt(ByteBuffer in, ByteArrayOutputStream out) {
        int value = in.getInt(in.position());
        copy(in, out, 4);
        return value;
    }

    private static void copyText(ByteBuffer in, ByteArrayOutputStream out) { copy(in, out, copyInt(in, out)); }

    private static void uuid(DataOutputStream out, UUID value) throws Exception {
        out.writeLong(value.getMostSignificantBits()); out.writeLong(value.getLeastSignificantBits());
    }

    private static void text(DataOutputStream out, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }
}
