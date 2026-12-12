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
            var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(other), String.valueOf(schema));
            assertEquals("Unsupported snapshot schema", error.getCause().getMessage());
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
        var player = new Participant(ACTIVE, "Monster", ParticipantRole.MONSTER_LOBBY, true, false,
                0, 0, 1, 123456789, MonsterRole.ZOMBIE, 0, 0, Map.of());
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
        var victim = new Participant(VICTIM, "Victim", ParticipantRole.MONSTER_LOBBY, true, false,
                10, 0, 2, 0, MonsterRole.ZOMBIE, 0, 0, Map.of()).withWallet(wallet);
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false);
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

    @Test void netSpendingTheWitchsStockAndPlacedTotemsRoundTrip() {
        var rules = RulesConfig.defaults();
        var wallet = MonsterWallet.EMPTY.credit(80).chooseRole(rules, MonsterRole.CREEPER).unlockCreeper(35)
                .buy(rules, MonsterRole.CREEPER, ShopOffer.POISON, 8);
        assertEquals(43, wallet.netSpent());
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        totems.put(new UUID(1, 0), byKiller(2, 800_000));
        totems.put(new UUID(2, 0), byKiller(1, 100).attendedAt(500_000));
        var current = withStock(withTotems(totems, wallet), 3);
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(current));
        assertEquals(current, decoded);
        assertEquals(3, decoded.witchTotemStock());
        assertEquals(43, decoded.participants().get(VICTIM).wallet().netSpent());
    }

    private static RoundSnapshot withStock(RoundSnapshot base, int stock) {
        return new RoundSnapshot(base.roundId(), base.sequence(), base.seed(), base.version(), base.rules(), base.phase(),
                base.pauseReason(), base.challengeNanos(), base.remainingPhaseNanos(), base.participants(), base.cleanShutdown(),
                base.timingUncertain(), base.result(), base.looseTotems(), base.adminPaused(), stock);
    }

    /** The End portal section of a round that knows none: no occupancy flag set, then empty counts of occupants, of those awaited back and of portals. */
    static final int END_PORTALS = 1 + 4 + 4 + 4;

    /** The stronghold count, written after the bounty locks and before the banked spending. */
    static final int STRONGHOLDS = 4;

    /** The banked spending count, written after the strongholds and before the End portals. */
    static final int BANKED_SPENDING = 4;

    @Test void bankedSpendingRoundTripsAndRejectsCorruption() {
        var guide = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false)
                .withWitch(WitchRecord.NONE.withGuideSeen().withSpent(180));
        var bare = new Participant(VICTIM, "Victim", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false)
                .withWitch(WitchRecord.NONE.withSpent(40));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, guide, VICTIM, bare), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(180, decoded.participants().get(KILLER).witch().spent());
        assertEquals(40, decoded.participants().get(VICTIM).witch().spent(), "Spending alone is remembered");

        int countAt = bytes.length - TROPHY_TAIL - END_PORTALS - (BANKED_SPENDING + 2 * (16 + 4));
        assertEquals(2, ByteBuffer.wrap(bytes).getInt(countAt));
        byte[] none = bytes.clone();
        ByteBuffer.wrap(none).putInt(countAt + 4 + 16, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(none), "A banked entry of nothing is corrupt");
        byte[] repeated = bytes.clone();
        System.arraycopy(bytes, countAt + 4, repeated, countAt + 4 + 16 + 4, 16);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(repeated));
    }

    /** One byte of a wallet's encoding (a gear piece's state, or its sneaking bow skill), read from {@code in} and rewritten to {@code out}. */
    private interface WalletByte { void rewrite(ByteBuffer in, ByteArrayOutputStream out); }

    private static final WalletByte KEEP = (in, out) -> copy(in, out, 1);

    /** {@code from} with each gear piece's state byte and each wallet's sneaking bow skill byte rewritten. */
    private static byte[] rewriteWallets(byte[] from, WalletByte gearState, WalletByte sneakSkill) {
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
            for (int skills = copyInt(in, out); skills > 0; skills--) { copyText(in, out); copy(in, out, 8); }
            copy(in, out, 4 + 1 + 4);
            for (int map = 0; map < 3; map++) for (int n = copyInt(in, out); n > 0; n--) { copyText(in, out); copy(in, out, 4); }
            for (int list = 0; list < 2; list++) for (int n = copyInt(in, out); n > 0; n--) {
                copy(in, out, 4); copyText(in, out); copy(in, out, 4); copyText(in, out); copy(in, out, 4);
                gearState.rewrite(in, out);
            }
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4); // Damage credits.
            copyText(in, out); // The parked body.
            copy(in, out, 1 + 8 + 4 + 4); // Ticket, investment, net spending, parked gear.
            sneakSkill.rewrite(in, out);
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4); // Gathered hits.
            copy(in, out, 8); // The life's human time.
        }
        copy(in, out, in.remaining());
        return out.toByteArray();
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
        assertArrayEquals(bytes, rewriteWallets(bytes, KEEP, KEEP), "The rewrite walks the current layout");
        for (byte bad : new byte[] {3, -1}) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> RoundSnapshotCodec.decode(rewriteWallets(bytes, (in, out) -> { in.get(); out.write(bad); }, KEEP)));
            assertInstanceOf(java.io.IOException.class, error.getCause(), "a decoding error, not a stray exception");
        }
        // The weapon (the last piece) recorded as worn.
        var count = new int[1];
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(rewriteWallets(bytes, (in, out) -> {
            byte state = in.get();
            out.write(++count[0] == 3 ? 0 : state); // 0 is the stored code of WORN.
        }, KEEP)));
        assertInstanceOf(java.io.IOException.class, error.getCause());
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

    @Test void bowSkillsAndGatheringRoundTripAndRejectCorruption() {
        var assault = Map.of(ShopOffer.ARMS_ASSAULT, 4, ShopOffer.ARMS_STEADY, 4);
        var gathered = Map.of(KILLER, new MonsterWallet.DamageCredit(3_000, 4_500, 4));
        var wallet = new MonsterWallet(15, true, assault, Map.of(), Map.of(), List.of(), List.of(), 0,
                Map.of(KILLER, new MonsterWallet.DamageCredit(2_000, 2_000, 2)), "", 0, CreeperTicket.NONE, 0, 0,
                gathered, java.util.Optional.of(BowSkill.QUIVER));
        var snapshot = withTotems(Map.of(), wallet);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        var decoded = RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).wallet();
        assertEquals(new BowArms(5, 5, 1, java.util.Set.of(BowSkill.QUIVER, BowSkill.GATHER)), decoded.bowArms());
        assertEquals(gathered, decoded.sortieGather());

        var breath = withTotems(Map.of(), new MonsterWallet(15, true, Map.of(ShopOffer.ARMS_HEAVY, 4), Map.of(), Map.of(),
                List.of(), List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), java.util.Optional.of(BowSkill.BREATH)));
        assertEquals(breath, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(breath)));

        for (byte bad : new byte[] {3, -1}) {
            var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(
                    rewriteWallets(bytes, KEEP, (in, out) -> { in.get(); out.write(bad); })));
            assertInstanceOf(java.io.IOException.class, error.getCause(), "a decoding error, not a stray exception");
        }
        // The held breath recorded for a wallet whose heavy bow is not at the top level.
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(
                rewriteWallets(bytes, KEEP, (in, out) -> { in.get(); out.write(2); })));
    }

    /** The bounty lock count, written after the human kill scores and before the strongholds. */
    static final int BOUNTY_LOCKS = 4;

    /** The human kill score count, written after the skin and monster kill counts and before the bounty locks. */
    static final int HUMAN_KILLS = 4;

    /** The skin and monster kill counts, written after the join order and before the human kill scores. */
    static final int HONOURS = 4 + 4;

    /** The administrator's pause flag and the shelter-waiver count, written right after the sorties. */
    private static final int ADMIN_TAIL = 1 + 4;
    /** The witch's stock, written after the shelter waivers and before the join order. */
    private static final int STOCK = 4;
    /** The heads' skin count and owner count of a round where nobody owns a head. */
    private static final int TROPHY_TAIL = 4 + 4;

    /**
     * What follows the sorties in the encoding of {@code snapshot}, a round with no pause, no waiver, no stock, no skin,
     * no kill tallies, no bounty lock, no stronghold, no banked spending, no End portal and no head.
     */
    private static int tail(RoundSnapshot snapshot) {
        return ADMIN_TAIL + STOCK + 4 + 16 * snapshot.joinOrder().size() + HONOURS + HUMAN_KILLS + BOUNTY_LOCKS
                + STRONGHOLDS + BANKED_SPENDING + END_PORTALS + TROPHY_TAIL;
    }

    @Test void sortiesRoundTripAndOnlyAMonsterOutHuntingKnowsItsQuarry() {
        var hunter = new Participant(VICTIM, "Victim", ParticipantRole.MONSTER_DEPLOYED, true, false,
                10, 0, 2, 0, MonsterRole.ZOMBIE, 0, 1, Map.of()).withSortie(Sortie.onto(KILLER, 3));
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, hunter, KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(new Sortie(java.util.Optional.of(KILLER), 3, true), RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).sortie());
        // Name the human as the hunter instead: a human is never out on a hunt.
        int idAt = bytes.length - tail(snapshot) - (16 + 4 + 1 + 16 + 1);
        assertEquals(VICTIM.getLeastSignificantBits(), ByteBuffer.wrap(bytes).getLong(idAt + 8));
        ByteBuffer.wrap(bytes).putLong(idAt, KILLER.getMostSignificantBits());
        ByteBuffer.wrap(bytes).putLong(idAt + 8, KILLER.getLeastSignificantBits());
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void witchRecordsRoundTripAndRejectUnknownParticipants() {
        var record = WitchRecord.NONE.withGuideSeen().supplied(2, Map.of(ShopOffer.BONUS_CHEST, 1, ShopOffer.BREAD, 2)).withLanded();
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false).withWitch(record);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(record, RoundSnapshotCodec.decode(bytes).participants().get(KILLER).witch());
        int countAt = bytes.length - tail(snapshot)
                - (4 + 4 + 16 + 1 + 4 + 1 + 4 + (4 + "bonusChest".length() + 4) + (4 + "bread".length() + 4));
        assertEquals(1, ByteBuffer.wrap(bytes).getInt(countAt));
        int idAt = countAt + 4;
        ByteBuffer.wrap(bytes).putLong(idAt, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void strongholdsRoundTripAndRejectUnknownOrRepeatedParticipants() {
        var found = new StrongholdPlace(1_204, 27, -660);
        var finder = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false)
                .withStronghold(found);
        var other = new Participant(VICTIM, "Victim", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, finder, VICTIM, other), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(java.util.Optional.of(found), decoded.participants().get(KILLER).strongholdFound());
        assertEquals(java.util.Optional.empty(), decoded.participants().get(VICTIM).strongholdFound());
        // The stronghold section sits before the banked spending: a count, then an id and three coordinates.
        int countAt = bytes.length - TROPHY_TAIL - END_PORTALS - BANKED_SPENDING - (4 + 16 + 4 + 4 + 4);
        assertEquals(1, ByteBuffer.wrap(bytes).getInt(countAt));
        assertEquals(1_204, ByteBuffer.wrap(bytes).getInt(countAt + 4 + 16));
        byte[] unknown = bytes.clone();
        ByteBuffer.wrap(unknown).putLong(countAt + 4, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(unknown));
        byte[] overcounted = bytes.clone();
        ByteBuffer.wrap(overcounted).putInt(countAt, 3);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(overcounted));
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
        int tail = tail(locked);
        // The last lock's remaining time must stay positive.
        byte[] spent = bytes.clone();
        ByteBuffer.wrap(spent).putLong(spent.length - tail - 4 - 4 - 8, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(spent));
        // A holder with no lock is never written.
        byte[] empty = bytes.clone();
        ByteBuffer.wrap(empty).putInt(bytes.length - tail - 4 - 4 - 2 * (16 + 8) - 4, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(empty));
    }

    private static RoundSnapshot withLocks(RoundSnapshot base, Map<UUID, Long> locks) {
        var players = new java.util.LinkedHashMap<>(base.participants());
        players.put(VICTIM, players.get(VICTIM).withHuntLocks(locks));
        return new RoundSnapshot(ROUND, 1, 1, 3, base.rules(), base.phase(), base.pauseReason(), base.challengeNanos(), 0,
                players, false, false, null, base.looseTotems());
    }

    @Test void threatsForUnknownParticipantsAreRejected() {
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false)
                .withThreat(new HumanThreat(1, 1, 0, java.util.Set.of()));
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, killer), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        int idAt = bytes.length - tail(snapshot) - 4 - 4 - (16 + 16);
        assertEquals(KILLER.getMostSignificantBits(), ByteBuffer.wrap(bytes).getLong(idAt));
        ByteBuffer.wrap(bytes).putLong(idAt, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void corruptRegistryCountsAndDuplicatesAreRejected() {
        var token = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
        var snapshot = withTotems(Map.of(token, byKiller(1, 5)));
        byte[] one = RoundSnapshotCodec.encode(snapshot);
        int tail = tail(snapshot);
        int countAt = one.length - tail - (4 + 4 + HUMAN_ENTRY) - 4 - 4 - 4;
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
        ByteBuffer.wrap(negative).putLong(one.length - tail - 4 - 4 - 4 - 4 - PLACE_FIELDS - 8, -1);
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
