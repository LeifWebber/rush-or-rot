package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.GameMode;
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

class RoundSnapshotCodecMigrationTest {
    private static final UUID ROUND = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID ACTIVE = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID RESPAWNING = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID LOBBY = UUID.fromString("00000000-0000-0000-0000-000000000003");

    @Test void oldSuccessTimersKeepElapsedTimeAndAreMigratedOnlyOnce() {
        var defaults = RulesConfig.defaults();
        var rules = RulesConfig.decode(defaults.encode().replace("successCelebrationMillis=" + defaults.successCelebrationMillis(), "successCelebrationMillis=600000"));
        for (var phase : List.of(RoundPhase.SETTLING, RoundPhase.CELEBRATING)) {
            for (long remaining : new long[]{600_000, 480_000, 420_000, 10_000}) {
                var snapshot = new RoundSnapshot(ROUND, 1, 1, 7, rules, phase, PauseReason.SETTLED, 123, remaining * 1_000_000,
                        Map.of(), true, false, new RoundResult(RoundResult.Kind.COMPLETED, null, "verified old finish"));
                // Without participants v4 has the same layout up to the result, but the old timer semantics.
                var bytes = withoutLooseTotems(withoutStock(withoutTrophies(encodeV22(snapshot))));
                ByteBuffer.wrap(bytes).putInt(4, 4);
                var migrated = RoundSnapshotCodec.decode(bytes);
                assertEquals(Math.max(0, remaining - 420_000), migrated.remainingPhaseMillis());
                assertEquals(123, migrated.challengeNanos());
                assertEquals(rules, migrated.rules());
                assertEquals(migrated, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(migrated)));
            }
        }
    }

    @Test void legacyTimerMigrationCannotTurnCorruptNegativeTimeIntoAValidSnapshot() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0x48525331); out.writeInt(4);
        uuid(out, ROUND); out.writeLong(1); out.writeLong(1); out.writeLong(7);
        text(out, RulesConfig.defaults().encode()); text(out, "CELEBRATING"); text(out, "SETTLED");
        out.writeLong(123); out.writeLong(-1); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(0); out.writeBoolean(true); text(out, "COMPLETED"); out.writeBoolean(false); text(out, "old finish");
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes.toByteArray()));
    }

    /**
     * scripts/server-restart.py reads this prefix without the codec. When this fails, the layout changed: update
     * read_snapshot_header there and raise its FIRST_PREFIX_SCHEMA to the schema that changed it.
     */
    @Test void identityAndTimingPrefixKeepsTheLayoutThatScriptsRead() throws Exception {
        var expected = new ByteArrayOutputStream();
        var out = new DataOutputStream(expected);
        out.writeInt(0x48525331); out.writeInt(RoundSnapshotCodec.SCHEMA);
        uuid(out, ROUND); out.writeLong(3); out.writeLong(-12345); out.writeLong(14);
        text(out, RulesConfig.defaults().encode()); text(out, "RUNNING"); text(out, "SERVER_STOPPED");
        out.writeLong(13_000_000_000L); out.writeLong(77); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(0); // The participant count follows directly.
        byte[] encoded = RoundSnapshotCodec.encode(new RoundSnapshot(ROUND, 3, -12345, 14, RulesConfig.defaults(),
                RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 13_000_000_000L, 77, Map.of(), true, false, null));
        assertArrayEquals(expected.toByteArray(), Arrays.copyOf(encoded, expected.size()));
    }

    @Test void schemaOnePreservesIdentityCounters() throws Exception {
        RoundSnapshot migrated = RoundSnapshotCodec.decode(schemaOneFixture());
        assertEquals(ROUND, migrated.roundId());
        assertEquals(7, migrated.version());
        assertEquals(123_456, migrated.challengeNanos());
        Participant active = migrated.participants().get(ACTIVE);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, active.role());
        assertEquals(98_765, active.humanNanos());
        assertEquals(25, active.joinedAtChallengeNanos());
        assertEquals(3, active.lifeSequence());
        assertTrue(active.monsterSkillReadyAtMillis().isEmpty());
        byte[] upgraded = RoundSnapshotCodec.encode(migrated);
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(upgraded).getInt(4));
        assertEquals(migrated, RoundSnapshotCodec.decode(upgraded));
    }

    @Test void schemaTwoMonsterUpgradeRetainsEligibilityAndRequiresItsInitialWait() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0x48525331); out.writeInt(2);
        uuid(out, ROUND); out.writeLong(4); out.writeLong(123); out.writeLong(7);
        text(out, RulesConfig.defaults().encode()); text(out, "RUNNING"); text(out, "NO_ONLINE_HUMANS");
        out.writeLong(123_456); out.writeLong(0); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(1);
        uuid(out, ACTIVE); text(out, "Monster"); text(out, "MONSTER_LOBBY");
        out.writeBoolean(false); out.writeBoolean(false); out.writeLong(98_765); out.writeLong(25);
        out.writeInt(3); out.writeBoolean(true); out.writeBoolean(true); out.writeBoolean(false);
        Participant monster = RoundSnapshotCodec.decode(bytes.toByteArray()).participants().get(ACTIVE);
        assertTrue(monster.revivalEntitled());
        assertEquals(3, monster.lifeSequence());
        assertEquals(98_765, monster.humanNanos());
        assertEquals(MonsterRole.ZOMBIE, monster.monsterRole());
        assertEquals(MonsterDimension.OVERWORLD, monster.monsterDimension());
        assertEquals(30_000_000_000L, monster.monsterCooldownNanos());
        assertEquals(0, monster.monsterDeploymentSequence());
        assertTrue(monster.monsterSkillReadyAtMillis().isEmpty());
    }

    @Test void schemaThreeMonsterStateUpgradesWithoutInventingSkillCooldowns() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0x48525331); out.writeInt(3);
        uuid(out, ROUND); out.writeLong(4); out.writeLong(123); out.writeLong(7);
        text(out, RulesConfig.defaults().encode()); text(out, "RUNNING"); text(out, "NO_ONLINE_HUMANS");
        out.writeLong(123_456); out.writeLong(0); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(1);
        uuid(out, ACTIVE); text(out, "Monster"); text(out, "MONSTER_DEPLOYED");
        out.writeBoolean(false); out.writeBoolean(false); out.writeLong(98_765); out.writeLong(25);
        out.writeInt(3); out.writeBoolean(true); out.writeBoolean(true);
        text(out, "SKELETON"); text(out, "NETHER"); out.writeLong(0); out.writeInt(9);
        out.writeBoolean(false);
        var migrated = RoundSnapshotCodec.decode(bytes.toByteArray());
        Participant monster = migrated.participants().get(ACTIVE);
        assertEquals(MonsterRole.SKELETON, monster.monsterRole());
        assertEquals(MonsterDimension.NETHER, monster.monsterDimension());
        assertEquals(9, monster.monsterDeploymentSequence());
        assertTrue(monster.monsterSkillReadyAtMillis().isEmpty());
        assertEquals(migrated, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(migrated)));
    }

    @Test void schemaFourAndFiveBooleanEntitlementsUpgradeToZeroOrOneCredit() throws Exception {
        for (int schema : new int[]{4, 5}) for (boolean entitled : List.of(false, true)) {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(0x48525331); out.writeInt(schema);
            uuid(out, ROUND); out.writeLong(4); out.writeLong(123); out.writeLong(7);
            text(out, RulesConfig.defaults().encode()); text(out, "RUNNING"); text(out, "NO_ONLINE_HUMANS");
            out.writeLong(123_456); out.writeLong(0); out.writeBoolean(true); out.writeBoolean(false);
            out.writeInt(1);
            uuid(out, ACTIVE); text(out, "Monster"); text(out, "MONSTER_LOBBY");
            out.writeBoolean(false); out.writeBoolean(false); out.writeLong(98_765); out.writeLong(25);
            out.writeInt(3); out.writeBoolean(entitled); out.writeBoolean(true);
            text(out, "SKELETON"); text(out, "NETHER"); out.writeLong(0); out.writeInt(9);
            out.writeInt(1); text(out, MonsterSkill.SKELETON_QUIVER.id()); out.writeLong(123_000);
            out.writeBoolean(false);
            var migrated = RoundSnapshotCodec.decode(bytes.toByteArray());
            assertEquals(entitled ? 1 : 0, migrated.participants().get(ACTIVE).revivalCharges());
            assertEquals(migrated, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(migrated)));
        }
    }

    @Test void schemaSixRejectsNegativeRevivalCredits() {
        var player = new Participant(ACTIVE, "Monster", ParticipantRole.MONSTER_LOBBY, true, false,
                0, 0, 1, 123456789, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of());
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.NONE, 0, 0, Map.of(ACTIVE, player), true, false, null);
        byte[] bytes = encodeV22(snapshot);
        assertEquals(123456789, RoundSnapshotCodec.decode(bytes).participants().get(ACTIVE).revivalCharges());
        var buffer = ByteBuffer.wrap(bytes);
        boolean corrupted = false;
        for (int i = 8; i <= bytes.length - 4; i++) if (buffer.getInt(i) == 123456789) {
            buffer.putInt(i, -1); corrupted = true; break;
        }
        assertTrue(corrupted);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    private static final UUID VICTIM = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID KILLER = UUID.fromString("00000000-0000-0000-0000-000000000005");

    private static RoundSnapshot withTotems(Map<UUID, LooseTotem> totems) {
        return withTotems(totems, MonsterWallet.EMPTY);
    }

    private static RoundSnapshot withTotems(Map<UUID, LooseTotem> totems, MonsterWallet wallet) {
        var victim = new Participant(VICTIM, "Victim", ParticipantRole.MONSTER_LOBBY, true, false,
                10, 0, 2, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of()).withWallet(wallet);
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false);
        return new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, victim, KILLER, killer), false, false, null, totems);
    }

    @Test void schemaSixteenReadsNoCreeperTicketAndSeventeenKeepsIt() throws Exception {
        var wallet = MonsterWallet.EMPTY.credit(15).chooseRole(RulesConfig.defaults(), MonsterRole.ZOMBIE).park("parked-body");
        var old = withTotems(Map.of(), wallet);
        var migrated = RoundSnapshotCodec.decode(schemaSixteenFixture(old));
        assertEquals(old, migrated);
        assertEquals(CreeperTicket.NONE, migrated.participants().get(VICTIM).wallet().creeperTicket());

        var paid = withTotems(Map.of(), wallet.credit(40).unlockCreeper(40));
        byte[] encoded = encodeV22(paid);
        assertEquals(22, ByteBuffer.wrap(encoded).getInt(4));
        var decoded = RoundSnapshotCodec.decode(encoded);
        assertEquals(paid, decoded);
        assertEquals(CreeperTicket.PLAIN, decoded.participants().get(VICTIM).wallet().creeperTicket());
    }

    @Test void schemaEighteenReadsNoInvestmentAndNineteenKeepsIt() {
        // Before schema 27 a slot's only piece is the one worn.
        var piece = new MonsterWallet.GearPiece(0, MonsterWallet.GearSlot.HEAD, java.util.Set.of(MonsterRole.ZOMBIE), "helmet", 3,
                MonsterWallet.GearState.WORN);
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(piece), List.of(), 1, Map.of(),
                "parked-body", 0, CreeperTicket.NONE, 12_345, 0);
        byte[] v19 = encodeV22(withTotems(Map.of(), wallet));
        assertEquals(22, ByteBuffer.wrap(v19).getInt(4));
        var decoded = RoundSnapshotCodec.decode(v19).participants().get(VICTIM).wallet();
        assertEquals(wallet, decoded);
        assertEquals(12_345, decoded.sortieInvestment());
        assertEquals(3, decoded.gear().getFirst().paid());

        var migrated = RoundSnapshotCodec.decode(asSchemaEighteen(v19)).participants().get(VICTIM).wallet();
        assertEquals(0, migrated.sortieInvestment());
        assertEquals(0, migrated.gear().getFirst().paid());
        assertEquals(new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(),
                List.of(new MonsterWallet.GearPiece(0, MonsterWallet.GearSlot.HEAD, java.util.Set.of(MonsterRole.ZOMBIE), "helmet", 0,
                        MonsterWallet.GearState.WORN)),
                List.of(), 1, Map.of(), "parked-body"), migrated);
    }

    @Test void schemaTwentyStoresEveryCreeperTicketGrade() {
        for (var ticket : CreeperTicket.values()) {
            var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(),
                    "parked-body", 0, ticket, 5_000, 0);
            var snapshot = withTotems(Map.of(), wallet);
            byte[] bytes = encodeV22(snapshot);
            assertEquals(22, ByteBuffer.wrap(bytes).getInt(4));
            assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
            assertEquals(ticket, RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).wallet().creeperTicket());
        }
    }

    @Test void schemaNineteenTurnsAChargeHeldWithATicketIntoAChargedTicketAndDropsOneWithout() {
        var rules = RulesConfig.defaults();
        var plain = MonsterWallet.EMPTY.credit(55).chooseRole(rules, MonsterRole.CREEPER).unlockCreeper(35)
                .buy(rules, MonsterRole.CREEPER, ShopOffer.POISON, 8);
        var unpaid = plain.useCreeperTicket();
        for (int at : new int[] {IN_BOUGHT, IN_ORDER, IN_ACTIVE, IN_PARKED_GOODS}) {
            // The human's empty wallet gets the charge too, with no ticket: it is dropped there.
            assertEquals(withTotems(Map.of(), unspent(plain.struckByLightning())),
                    RoundSnapshotCodec.decode(asSchemaNineteen(encodeV22(withTotems(Map.of(), plain)), at)));
            assertEquals(withTotems(Map.of(), unspent(unpaid)),
                    RoundSnapshotCodec.decode(asSchemaNineteen(encodeV22(withTotems(Map.of(), unpaid)), at)));
        }
        var held = RoundSnapshotCodec.decode(asSchemaNineteen(encodeV22(withTotems(Map.of(), plain)), NOWHERE));
        assertEquals(CreeperTicket.PLAIN, held.participants().get(VICTIM).wallet().creeperTicket());
        assertEquals(1, held.participants().get(VICTIM).wallet().ordered(ShopOffer.POISON));
        assertEquals(withTotems(Map.of(), unspent(plain)), held);
    }

    /** {@code wallet} as a schema before 22 reads it: nothing net spent. */
    private static MonsterWallet unspent(MonsterWallet wallet) {
        return new MonsterWallet(wallet.coins(), wallet.roleChosen(), wallet.bought(), wallet.order(), wallet.active(),
                wallet.gear(), wallet.activeGear(), wallet.nextGearSerial(), wallet.sortieDamage(), wallet.parked(),
                wallet.parkedGear(), wallet.creeperTicket(), wallet.sortieInvestment(), 0);
    }

    @Test void schemaTwentyOneAndEarlierReadNoNetSpendingNoStockAndDropEveryUnplacedTotem() {
        var rules = RulesConfig.defaults();
        var wallet = MonsterWallet.EMPTY.credit(80).chooseRole(rules, MonsterRole.CREEPER).unlockCreeper(35)
                .buy(rules, MonsterRole.CREEPER, ShopOffer.POISON, 8);
        assertEquals(43, wallet.netSpent());
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        totems.put(new UUID(1, 0), byKiller(2, 800_000));
        totems.put(new UUID(2, 0), byKiller(1, 100).attendedAt(500_000));
        var current = withStock(withTotems(totems, wallet), 3);
        byte[] v22 = encodeV22(current);
        assertEquals(22, ByteBuffer.wrap(v22).getInt(4));
        assertEquals(current, RoundSnapshotCodec.decode(v22));
        assertEquals(3, RoundSnapshotCodec.decode(v22).witchTotemStock());
        assertEquals(43, RoundSnapshotCodec.decode(v22).participants().get(VICTIM).wallet().netSpent());

        for (int schema : new int[] {21, 20}) {
            var migrated = RoundSnapshotCodec.decode(asOlderSchema(v22, schema, NOWHERE));
            assertTrue(migrated.looseTotems().isEmpty(), "Entries without a place are dropped; the platform's sweep removes their entities");
            assertEquals(0, migrated.witchTotemStock());
            assertEquals(0, migrated.participants().get(VICTIM).wallet().netSpent());
            assertEquals(withTotems(Map.of(), unspent(wallet)), migrated);
        }
    }

    private static RoundSnapshot withStock(RoundSnapshot base, int stock) {
        return new RoundSnapshot(base.roundId(), base.sequence(), base.seed(), base.version(), base.rules(), base.phase(),
                base.pauseReason(), base.challengeNanos(), base.remainingPhaseNanos(), base.participants(), base.cleanShutdown(),
                base.timingUncertain(), base.result(), base.looseTotems(), base.adminPaused(), stock);
    }

    /** Where {@link #asSchemaNineteen} adds the retired charged offer: a wallet offer map, its parked goods, or nowhere. */
    private static final int NOWHERE = -1, IN_BOUGHT = 0, IN_ORDER = 1, IN_ACTIVE = 2, IN_PARKED_GOODS = 3;

    /** The current encoding rewritten in the schema-18 layout: no key price after each gear item, no sortie investment. */
    private static byte[] asSchemaEighteen(byte[] v20) { return asOlderSchema(v20, 18, NOWHERE); }

    /** The current encoding rewritten in the schema-19 layout, with one charged offer at {@code chargedAt} in each wallet. */
    private static byte[] asSchemaNineteen(byte[] v20, int chargedAt) { return asOlderSchema(v20, 19, chargedAt); }

    /**
     * The current encoding rewritten in the schema-18 to -21 layout. Before 22: no net spending after each wallet, no
     * place or attendance after each loose totem, no witch's stock before the heads. Before 21: no heads at the end.
     * Before 20: the creeper ticket as a flag followed by the parked goods, and, before 19, no key price after each gear
     * item and no sortie investment.
     */
    /** The current encoding of a result-free round rewritten in the schema-18 to -21 layout; see below. */
    static byte[] asOlderSchema(byte[] v22, int schema) { return asOlderSchema(v22, schema, NOWHERE); }

    private static byte[] asOlderSchema(byte[] v22, int schema, int chargedAt) {
        var in = ByteBuffer.wrap(v22);
        var out = new ByteArrayOutputStream();
        copy(in, out, 4 + 4 + 16 + 8 + 8 + 8);
        for (int i = 0; i < 3; i++) copyText(in, out); // Rules, phase, pause reason.
        copy(in, out, 8 + 8 + 1 + 1);
        for (int participants = copyInt(in, out); participants > 0; participants--) {
            copy(in, out, 16); copyText(in, out); copyText(in, out);
            copy(in, out, 1 + 1 + 8 + 8 + 4 + 4);
            copyText(in, out); copyText(in, out);
            copy(in, out, 8 + 4);
            for (int skills = copyInt(in, out); skills > 0; skills--) { copyText(in, out); copy(in, out, 8); }
            copy(in, out, 4 + 1 + 4);
            for (int map = 0; map < 3; map++) {
                int n = in.getInt();
                writeInt(out, n + (map == chargedAt ? 1 : 0));
                for (; n > 0; n--) { copyText(in, out); copy(in, out, 4); }
                if (map == chargedAt) writeCharged(out);
            }
            for (int list = 0; list < 2; list++) for (int n = copyInt(in, out); n > 0; n--) {
                copy(in, out, 4); copyText(in, out); copy(in, out, 4); copyText(in, out);
                if (schema >= 19) copy(in, out, 4); else in.getInt(); // The key's price.
            }
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4);
            copyText(in, out);
            if (schema >= 20) copy(in, out, 1);
            else {
                out.write(in.get() != 0 ? 1 : 0); // The ticket, as a flag.
                writeInt(out, chargedAt == IN_PARKED_GOODS ? 1 : 0);
                if (chargedAt == IN_PARKED_GOODS) writeCharged(out);
            }
            if (schema >= 19) copy(in, out, 8); else in.getLong(); // The sortie investment.
            in.getInt(); // Net spending.
            copy(in, out, 8);
        }
        if (in.get(in.position()) != 0) throw new IllegalArgumentException("Only result-free fixtures are rewritten");
        copy(in, out, 1);
        for (int totems = copyInt(in, out); totems > 0; totems--) {
            copy(in, out, 16 + 16 + 4); copyText(in, out);
            if (copyBoolean(in, out)) copy(in, out, 16);
            copy(in, out, 8);
            in.position(in.position() + 4 + in.getInt(in.position()) + 12); // The place.
            if (in.get() != 0) in.getLong(); // When someone was last near it.
        }
        copy(in, out, in.remaining() - STOCK - TROPHY_TAIL); // Everything up to the witch's stock.
        in.getInt(); // The witch's stock.
        if (schema >= 21) copy(in, out, TROPHY_TAIL);
        else assertEquals(0, in.getLong(), "Older schemas have no trophies");
        byte[] older = out.toByteArray();
        ByteBuffer.wrap(older).putInt(4, schema);
        return older;
    }

    /**
     * {@code snapshot}'s current encoding in the schema-22 layout, which every older-schema rewrite here starts from.
     * Only for a round where nobody owns a head.
     */
    static byte[] encodeV22(RoundSnapshot snapshot) {
        return currentAsV22(RoundSnapshotCodec.encode(snapshot), snapshot.joinOrder().size());
    }

    /**
     * A current encoding rewritten in the schema-22 layout, of a round without heads, human kills, bounty locks or
     * strongholds found where {@code entered} participants entered play. A schema bump adds its step here only.
     */
    static byte[] currentAsV22(byte[] current, int entered) {
        return asSchemaTwentyTwo(asSchemaTwentyThree(asSchemaTwentyFour(asSchemaTwentyFive(asSchemaTwentySix(asSchemaTwentySeven(asSchemaTwentyEight(
                asSchemaTwentyNine(asSchemaThirty(asSchemaThirtyOne(current))))))))), entered);
    }

    /** {@code v32} without each wallet's sneaking bow skill and gathered hits; only for wallets with neither. */
    static byte[] asSchemaThirtyOne(byte[] v32) {
        return rewriteGear(v32, 31, (in, out) -> copy(in, out, 1));
    }

    /**
     * The v31 End portal section of a round that knows none: no occupancy flag set, then empty counts of occupants, of
     * those awaited back and of portals.
     */
    static final int END_PORTALS = 1 + 4 + 4 + 4;

    /** {@code v31}, of a round without heads that knows no End portal and whose End is empty, without its v31 section. */
    static byte[] asSchemaThirty(byte[] v31) {
        int at = v31.length - TROPHY_TAIL - END_PORTALS;
        assertEquals(0, ByteBuffer.wrap(v31).getLong(v31.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, v31[at], "Only a round whose End is empty");
        assertEquals(0, ByteBuffer.wrap(v31).getInt(at + 1), "Only a round with nobody counted in the End");
        assertEquals(0, ByteBuffer.wrap(v31).getInt(at + 5), "Only a round awaiting nobody back");
        assertEquals(0, ByteBuffer.wrap(v31).getInt(at + 9), "Only a round that knows no End portal");
        byte[] v30 = new byte[v31.length - END_PORTALS];
        System.arraycopy(v31, 0, v30, 0, at);
        System.arraycopy(v31, at + END_PORTALS, v30, at, v31.length - at - END_PORTALS);
        ByteBuffer.wrap(v30).putInt(4, 30);
        return v30;
    }

    /**
     * {@code v30} with a worn flag in place of each gear piece's state and without the count of gear a parked body set
     * out with after each wallet; only for wallets with nothing in the locker.
     */
    static byte[] asSchemaTwentyNine(byte[] v30) {
        return rewriteGear(v30, 29, (in, out) -> {
            byte state = in.get();
            assertNotEquals(MonsterWallet.GearState.STORED.ordinal(), (int) state, "Schema 29 has no locker");
            out.write(state == MonsterWallet.GearState.WORN.ordinal() ? 1 : 0);
        });
    }

    /** The v28 stronghold count, written after the v26 bounty locks and before the v21 heads. */
    static final int STRONGHOLDS = 4;

    /** {@code v28}, of a round without heads where nobody found a stronghold, without its empty v28 count. */
    static byte[] asSchemaTwentySeven(byte[] v28) {
        int at = v28.length - TROPHY_TAIL - STRONGHOLDS;
        assertEquals(0, ByteBuffer.wrap(v28).getLong(v28.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, ByteBuffer.wrap(v28).getInt(at), "Only a round where nobody found a stronghold");
        byte[] v27 = new byte[v28.length - STRONGHOLDS];
        System.arraycopy(v28, 0, v27, 0, at);
        System.arraycopy(v28, at + STRONGHOLDS, v27, at, v28.length - at - STRONGHOLDS);
        ByteBuffer.wrap(v27).putInt(4, 27);
        return v27;
    }

    /** The v29 banked spending count, written after the v28 strongholds and before the v21 heads. */
    static final int BANKED_SPENDING = 4;

    /** {@code v29}, of a round without heads where no earlier monster life banked spending, without its empty v29 count. */
    static byte[] asSchemaTwentyEight(byte[] v29) {
        int at = v29.length - TROPHY_TAIL - BANKED_SPENDING;
        assertEquals(0, ByteBuffer.wrap(v29).getLong(v29.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, ByteBuffer.wrap(v29).getInt(at), "Only a round where no earlier life banked spending");
        byte[] v28 = new byte[v29.length - BANKED_SPENDING];
        System.arraycopy(v29, 0, v28, 0, at);
        System.arraycopy(v29, at + BANKED_SPENDING, v28, at, v29.length - at - BANKED_SPENDING);
        ByteBuffer.wrap(v28).putInt(4, 28);
        return v28;
    }

    @Test void bankedSpendingRoundTripsAndSchemaTwentyEightAndEarlierBankNone() {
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

        var forgotten = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, guide.withWitch(WitchRecord.NONE.withGuideSeen()), VICTIM, bare.withWitch(WitchRecord.NONE)),
                false, false, null);
        byte[] v28 = asSchemaTwentyEight(asSchemaTwentyNine(asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(forgotten)))));
        assertEquals(28, ByteBuffer.wrap(v28).getInt(4));
        assertEquals(forgotten, RoundSnapshotCodec.decode(v28));

        int countAt = bytes.length - TROPHY_TAIL - END_PORTALS - (BANKED_SPENDING + 2 * (16 + 4));
        assertEquals(2, ByteBuffer.wrap(bytes).getInt(countAt));
        byte[] none = bytes.clone();
        ByteBuffer.wrap(none).putInt(countAt + 4 + 16, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(none), "A banked entry of nothing is corrupt");
        byte[] repeated = bytes.clone();
        System.arraycopy(bytes, countAt + 4, repeated, countAt + 4 + 16 + 4, 16);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(repeated));
    }

    /** {@code v27} without the worn flag after each gear piece's key price. */
    static byte[] asSchemaTwentySix(byte[] v27) {
        return rewriteGear(v27, 26, (in, out) -> in.get());
    }

    /** What follows a gear piece's key price, read from {@code in} and rewritten to {@code out}. */
    private interface GearTail { void rewrite(ByteBuffer in, ByteArrayOutputStream out); }

    /**
     * {@code from}, labelled {@code schema}, with each gear piece's tail after its key price rewritten. From schema 31
     * down, each wallet's trailing sneaking bow skill and gathered hits are dropped (they must be none), and from 29
     * down its count of the gear its parked body set out with.
     */
    private static byte[] rewriteGear(byte[] from, int schema, GearTail tail) {
        return rewriteGear(from, schema, tail, (in, out) -> copy(in, out, 1));
    }

    /** {@link #rewriteGear(byte[], int, GearTail)}, with each schema-32 wallet's sneaking bow skill byte rewritten too. */
    private static byte[] rewriteGear(byte[] from, int schema, GearTail tail, GearTail sneakSkill) {
        var in = ByteBuffer.wrap(from);
        boolean parkedGearIn = in.getInt(4) >= 30;
        boolean bowArmsIn = in.getInt(4) >= 32;
        var out = new ByteArrayOutputStream();
        copy(in, out, 4 + 4 + 16 + 8 + 8 + 8);
        for (int i = 0; i < 3; i++) copyText(in, out); // Rules, phase, pause reason.
        copy(in, out, 8 + 8 + 1 + 1);
        for (int participants = copyInt(in, out); participants > 0; participants--) {
            copy(in, out, 16); copyText(in, out); copyText(in, out);
            copy(in, out, 1 + 1 + 8 + 8 + 4 + 4);
            copyText(in, out); copyText(in, out);
            copy(in, out, 8 + 4);
            for (int skills = copyInt(in, out); skills > 0; skills--) { copyText(in, out); copy(in, out, 8); }
            copy(in, out, 4 + 1 + 4);
            for (int map = 0; map < 3; map++) for (int n = copyInt(in, out); n > 0; n--) { copyText(in, out); copy(in, out, 4); }
            for (int list = 0; list < 2; list++) for (int n = copyInt(in, out); n > 0; n--) {
                copy(in, out, 4); copyText(in, out); copy(in, out, 4); copyText(in, out); copy(in, out, 4);
                tail.rewrite(in, out);
            }
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4);
            copyText(in, out);
            copy(in, out, 1 + 8 + 4);
            if (parkedGearIn && schema >= 30) copy(in, out, 4);
            else if (parkedGearIn) in.getInt(); // The gear the parked body set out with.
            if (bowArmsIn && schema >= 32) {
                sneakSkill.rewrite(in, out);
                for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4);
            } else if (bowArmsIn) {
                assertEquals(0, in.get(), "Schema 31 has no bow skill");
                assertEquals(0, in.getInt(), "Schema 31 gathers nothing");
            }
            copy(in, out, 8);
        }
        copy(in, out, in.remaining());
        byte[] older = out.toByteArray();
        ByteBuffer.wrap(older).putInt(4, schema);
        return older;
    }

    @Test void schemaTwentySixWearsTheNewestArmourOfEachSlot() {
        var zombie = java.util.Set.of(MonsterRole.ZOMBIE);
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                new MonsterWallet.GearPiece(0, MonsterWallet.GearSlot.HEAD, zombie, "iron", 3),
                new MonsterWallet.GearPiece(2, MonsterWallet.GearSlot.HEAD, zombie, "gold", 3),
                new MonsterWallet.GearPiece(1, MonsterWallet.GearSlot.MAINHAND, zombie, "sword", 3)),
                List.of(new MonsterWallet.GearPiece(3, MonsterWallet.GearSlot.CHEST, zombie, "chain", 3)), 4, Map.of(),
                "parked-body", 0, CreeperTicket.NONE, 0, 0);
        var snapshot = withTotems(Map.of(), wallet);
        assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot)), "an unworn kit stays unworn");
        byte[] v26 = asSchemaTwentySix(asSchemaTwentySeven(asSchemaTwentyEight(asSchemaTwentyNine(asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(snapshot)))))));
        assertEquals(26, ByteBuffer.wrap(v26).getInt(4));
        var migrated = RoundSnapshotCodec.decode(v26).participants().get(VICTIM).wallet();
        assertEquals(List.of(false, true, false), migrated.gear().stream().map(MonsterWallet.GearPiece::worn).toList());
        assertTrue(migrated.activeGear().getFirst().worn(), "a deployed kit keeps wearing what it wore");
        var worn = withTotems(Map.of(), migrated);
        assertEquals(worn, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(worn)));
    }

    private static MonsterWallet.GearPiece piece(int serial, MonsterWallet.GearSlot slot, MonsterWallet.GearState state) {
        return new MonsterWallet.GearPiece(serial, slot, java.util.Set.of(MonsterRole.ZOMBIE), "item" + serial, 3, state);
    }

    @Test void schemasTwentySevenToTwentyNineReadTheirWornFlagAsWornOrCarried() {
        var worn = MonsterWallet.GearState.WORN; var carried = MonsterWallet.GearState.CARRIED;
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, carried), piece(1, MonsterWallet.GearSlot.HEAD, worn),
                piece(2, MonsterWallet.GearSlot.MAINHAND, carried), piece(3, MonsterWallet.GearSlot.FEET, carried)),
                List.of(piece(4, MonsterWallet.GearSlot.CHEST, worn), piece(5, MonsterWallet.GearSlot.LEGS, carried)), 6, Map.of());
        var snapshot = withTotems(Map.of(), wallet);
        byte[] v29 = asSchemaTwentyNine(asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(snapshot))));
        assertEquals(29, ByteBuffer.wrap(v29).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(v29), "the older feet stay off, as schema 29 recorded them");
        byte[] v27 = asSchemaTwentySeven(asSchemaTwentyEight(v29));
        assertEquals(27, ByteBuffer.wrap(v27).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(v27), "schema 27 recorded the same flag");
    }

    @Test void schemaThirtyKeepsTheLockerAndRejectsAnUnknownOrImpossibleState() {
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.STORED),
                piece(1, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.WORN),
                piece(2, MonsterWallet.GearSlot.MAINHAND, MonsterWallet.GearState.STORED)), List.of(), 3, Map.of());
        var snapshot = withTotems(Map.of(), wallet);
        byte[] v30 = asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(snapshot)));
        assertEquals(30, ByteBuffer.wrap(v30).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(v30));
        for (byte bad : new byte[] {3, -1}) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> RoundSnapshotCodec.decode(rewriteGear(v30, 30, (in, out) -> { in.get(); out.write(bad); })));
            assertInstanceOf(java.io.IOException.class, error.getCause(), "a decoding error, not a stray exception");
        }
        // The weapon (the last piece) recorded as worn.
        var count = new int[1];
        var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(rewriteGear(v30, 30, (in, out) -> {
            byte state = in.get();
            out.write(++count[0] == 3 ? MonsterWallet.GearState.WORN.ordinal() : state);
        })));
        assertInstanceOf(java.io.IOException.class, error.getCause());
    }

    @Test void schemaThirtyKeepsTheGearAParkedBodySetOutWithAndOlderSchemasReadNone() {
        var wallet = new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), List.of(
                piece(0, MonsterWallet.GearSlot.HEAD, MonsterWallet.GearState.WORN)), List.of(), 9, Map.of(),
                "parked-body", 7, CreeperTicket.NONE, 0, 0);
        var snapshot = withTotems(Map.of(), wallet);
        byte[] v30 = asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(snapshot)));
        assertEquals(snapshot, RoundSnapshotCodec.decode(v30));
        assertEquals(7, RoundSnapshotCodec.decode(v30).participants().get(VICTIM).wallet().parkedGear());

        byte[] v29 = asSchemaTwentyNine(v30);
        assertEquals(29, ByteBuffer.wrap(v29).getInt(4));
        var migrated = RoundSnapshotCodec.decode(v29).participants().get(VICTIM).wallet();
        assertEquals("parked-body", migrated.parked());
        assertEquals(0, migrated.parkedGear(), "an older parked body's gear is unknown and counts as none");
        var expected = withTotems(Map.of(), new MonsterWallet(15, true, Map.of(), Map.of(), Map.of(), wallet.gear(), List.of(),
                9, Map.of(), "parked-body"));
        assertEquals(expected, RoundSnapshotCodec.decode(v29));
        assertEquals(expected, RoundSnapshotCodec.decode(asSchemaTwentySeven(asSchemaTwentyEight(v29))));
    }

    @Test void schemaThirtyTwoKeepsBowSkillsAndGatheringAndOlderSchemasReadNone() {
        var assault = Map.of(ShopOffer.ARMS_ASSAULT, 4, ShopOffer.ARMS_STEADY, 4);
        var gathered = Map.of(KILLER, new MonsterWallet.DamageCredit(3_000, 4_500, 4));
        var wallet = new MonsterWallet(15, true, assault, Map.of(), Map.of(), List.of(), List.of(), 0,
                Map.of(KILLER, new MonsterWallet.DamageCredit(2_000, 2_000, 2)), "", 0, CreeperTicket.NONE, 0, 0,
                gathered, java.util.Optional.of(BowSkill.QUIVER));
        var snapshot = withTotems(Map.of(), wallet);
        byte[] v32 = RoundSnapshotCodec.encode(snapshot);
        assertEquals(32, ByteBuffer.wrap(v32).getInt(4));
        assertEquals(snapshot, RoundSnapshotCodec.decode(v32));
        var decoded = RoundSnapshotCodec.decode(v32).participants().get(VICTIM).wallet();
        assertEquals(new BowArms(5, 5, 1, java.util.Set.of(BowSkill.QUIVER, BowSkill.GATHER)), decoded.bowArms());
        assertEquals(gathered, decoded.sortieGather());

        var breath = withTotems(Map.of(), new MonsterWallet(15, true, Map.of(ShopOffer.ARMS_HEAVY, 4), Map.of(), Map.of(),
                List.of(), List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), java.util.Optional.of(BowSkill.BREATH)));
        assertEquals(breath, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(breath)));

        for (byte bad : new byte[] {3, -1}) {
            var error = assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(
                    rewriteGear(v32, 32, (in, out) -> copy(in, out, 1), (in, out) -> { in.get(); out.write(bad); })));
            assertInstanceOf(java.io.IOException.class, error.getCause(), "a decoding error, not a stray exception");
        }
        // The held breath recorded for a wallet whose heavy bow is not at the top level.
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(
                rewriteGear(v32, 32, (in, out) -> copy(in, out, 1), (in, out) -> { in.get(); out.write(2); })));

        // Schema 31 never bought a bow upgrade: older wallets read no skill and nothing gathered.
        var plain = withTotems(Map.of(), new MonsterWallet(15, true, Map.of(ShopOffer.SOULCATCHER_TIER, 1), Map.of(), Map.of(),
                List.of(), List.of(), 0, Map.of(KILLER, new MonsterWallet.DamageCredit(2_000, 2_000, 2))));
        byte[] v31 = asSchemaThirtyOne(RoundSnapshotCodec.encode(plain));
        assertEquals(31, ByteBuffer.wrap(v31).getInt(4));
        assertEquals(RoundSnapshotCodec.encode(plain).length - 2 * (1 + 4), v31.length,
                "both participants' wallets lose a skill byte and an empty count");
        assertEquals(plain, RoundSnapshotCodec.decode(v31));
        assertEquals(plain, RoundSnapshotCodec.decode(asSchemaThirty(v31)), "and so does a round from before the End portals");
    }

    /** The v26 bounty lock count, written after the v25 human kill scores and before the v21 heads. */
    static final int BOUNTY_LOCKS = 4;

    /** {@code v26}, of a round without heads where no bounty is locked, without its empty v26 count. */
    static byte[] asSchemaTwentyFive(byte[] v26) {
        int at = v26.length - TROPHY_TAIL - BOUNTY_LOCKS;
        assertEquals(0, ByteBuffer.wrap(v26).getLong(v26.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, ByteBuffer.wrap(v26).getInt(at), "Only a round where no bounty is locked");
        byte[] v25 = new byte[v26.length - BOUNTY_LOCKS];
        System.arraycopy(v26, 0, v25, 0, at);
        System.arraycopy(v26, at + BOUNTY_LOCKS, v25, at, v26.length - at - BOUNTY_LOCKS);
        ByteBuffer.wrap(v25).putInt(4, 25);
        return v25;
    }

    /** The v25 human kill score count, written after the v24 counts and before the v21 heads. */
    static final int HUMAN_KILLS = 4;

    /** {@code v25}, of a round without heads where no life killed another human, without its empty v25 count. */
    static byte[] asSchemaTwentyFour(byte[] v25) {
        int at = v25.length - TROPHY_TAIL - HUMAN_KILLS;
        assertEquals(0, ByteBuffer.wrap(v25).getLong(v25.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, ByteBuffer.wrap(v25).getInt(at), "Only a round where no life killed another human");
        byte[] v24 = new byte[v25.length - HUMAN_KILLS];
        System.arraycopy(v25, 0, v24, 0, at);
        System.arraycopy(v25, at + HUMAN_KILLS, v24, at, v25.length - at - HUMAN_KILLS);
        ByteBuffer.wrap(v24).putInt(4, 24);
        return v24;
    }

    /** The v24 skin and monster kill counts, written after the join order and before the v21 heads. */
    static final int HONOURS = 4 + 4;

    /** {@code v24}, of a round without heads, skins or monster kills, without its two empty v24 counts. */
    static byte[] asSchemaTwentyThree(byte[] v24) {
        int at = v24.length - TROPHY_TAIL - HONOURS;
        assertEquals(0, ByteBuffer.wrap(v24).getLong(v24.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(0, ByteBuffer.wrap(v24).getLong(at), "Only a round without skins or monster kills");
        byte[] v23 = new byte[v24.length - HONOURS];
        System.arraycopy(v24, 0, v23, 0, at);
        System.arraycopy(v24, at + HONOURS, v23, at, v24.length - at - HONOURS);
        ByteBuffer.wrap(v23).putInt(4, 23);
        return v23;
    }

    /** {@code v23}, of a round without heads where {@code entered} participants entered play, without its v23 join order. */
    static byte[] asSchemaTwentyTwo(byte[] v23, int entered) {
        int length = 4 + 16 * entered, at = v23.length - TROPHY_TAIL - length;
        assertEquals(0, ByteBuffer.wrap(v23).getLong(v23.length - TROPHY_TAIL), "Only a round without heads");
        assertEquals(entered, ByteBuffer.wrap(v23).getInt(at));
        byte[] v22 = new byte[v23.length - length];
        System.arraycopy(v23, 0, v22, 0, at);
        System.arraycopy(v23, at + length, v22, at, v23.length - at - length);
        ByteBuffer.wrap(v22).putInt(4, 22);
        return v22;
    }

    private static void writeInt(ByteArrayOutputStream out, int value) { out.writeBytes(ByteBuffer.allocate(4).putInt(value).array()); }

    private static void writeCharged(ByteArrayOutputStream out) {
        byte[] id = "charged".getBytes(StandardCharsets.UTF_8);
        writeInt(out, id.length); out.writeBytes(id); writeInt(out, 1);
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

    private static boolean copyBoolean(ByteBuffer in, ByteArrayOutputStream out) {
        boolean value = in.get(in.position()) != 0;
        copy(in, out, 1);
        return value;
    }

    /** The schema-16 layout for these fixtures: simple wallets, optional loose totems, and empty trailing tables. */
    private static byte[] schemaSixteenFixture(RoundSnapshot snapshot) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0x48525331); out.writeInt(16);
        uuid(out, snapshot.roundId());
        out.writeLong(snapshot.sequence()); out.writeLong(snapshot.seed()); out.writeLong(snapshot.version());
        text(out, snapshot.rules().encode()); text(out, snapshot.phase().name()); text(out, snapshot.pauseReason().name());
        out.writeLong(snapshot.challengeNanos()); out.writeLong(snapshot.remainingPhaseNanos());
        out.writeBoolean(snapshot.cleanShutdown()); out.writeBoolean(snapshot.timingUncertain());
        out.writeInt(snapshot.participants().size());
        for (var id : snapshot.participants().keySet().stream().sorted().toList()) {
            var p = snapshot.participants().get(id);
            uuid(out, id); text(out, p.name()); text(out, p.role().name());
            out.writeBoolean(p.online()); out.writeBoolean(p.ready()); out.writeLong(p.humanNanos());
            out.writeLong(p.joinedAtChallengeNanos()); out.writeInt(p.lifeSequence()); out.writeInt(p.revivalCharges());
            text(out, p.monsterRole().name()); text(out, p.monsterDimension().name());
            out.writeLong(p.monsterCooldownNanos()); out.writeInt(p.monsterDeploymentSequence()); out.writeInt(0);
            out.writeInt(p.wallet().coins()); out.writeBoolean(p.wallet().roleChosen()); out.writeInt(p.wallet().nextGearSerial());
            for (int i = 0; i < 6; i++) out.writeInt(0); // Bought, ordered, carried, gear, carried gear, damage.
            text(out, p.wallet().parked());
            out.writeLong(p.lifeHumanNanos());
        }
        out.writeBoolean(false); // No round result.
        out.writeInt(snapshot.looseTotems().size());
        for (var entry : snapshot.looseTotems().entrySet()) {
            var totem = entry.getValue();
            uuid(out, entry.getKey()); uuid(out, totem.victim()); out.writeInt(totem.victimLife());
            text(out, totem.source().name()); out.writeBoolean(totem.killer().isPresent());
            if (totem.killer().isPresent()) uuid(out, totem.killer().get());
            out.writeLong(totem.droppedAtChallengeNanos());
        }
        for (int i = 0; i < 4; i++) out.writeInt(0); // Threats, hunt locks, witch records, quarries.
        out.writeBoolean(false); out.writeInt(0); // Admin pause and shelter waivers.
        return bytes.toByteArray();
    }

    /** The v16 tail: the administrator's pause flag and the shelter-waiver count. */
    private static final int ADMIN_TAIL = 1 + 4;
    /** The v22 witch's stock, written after the v16 tail and before the v21 heads. */
    private static final int STOCK = 4;

    /** The current encoding, already {@link #withoutTrophies}, without its v22 witch's stock, which an empty stock writes as 0. */
    private static byte[] withoutStock(byte[] v22) {
        assertEquals(0, ByteBuffer.wrap(v22).getInt(v22.length - STOCK));
        return java.util.Arrays.copyOf(v22, v22.length - STOCK);
    }

    /** The v21 tail of a round where nobody owns a head: the skin count and the owner count. */
    private static final int TROPHY_TAIL = 4 + 4;

    /** What follows the sorties in the current encoding of such a round, with no pause, no waiver and no stock. */
    private static final int TAIL = ADMIN_TAIL + STOCK + TROPHY_TAIL;

    /** The current encoding without its trailing v21 skin and owner counts, which a round without heads writes as 0. */
    private static byte[] withoutTrophies(byte[] v21) {
        assertEquals(0, ByteBuffer.wrap(v21).getLong(v21.length - TROPHY_TAIL));
        return java.util.Arrays.copyOf(v21, v21.length - TROPHY_TAIL);
    }

    @Test void schemaTwentyAndEarlierReadNoTrophies() {
        var wallet = MonsterWallet.EMPTY.credit(40).unlockCreeper(40);
        var snapshot = withTotems(Map.of(), wallet);
        byte[] v20 = asOlderSchema(encodeV22(snapshot), 20, NOWHERE);
        var migrated = RoundSnapshotCodec.decode(v20);
        assertEquals(withTotems(Map.of(), unspent(wallet)), migrated);
        migrated.participants().values().forEach(p -> assertEquals(Trophies.NONE, p.trophies()));
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(RoundSnapshotCodec.encode(migrated)).getInt(4));
        // Schema 21 always writes the table, and schema 20 never has one.
        byte[] v21 = v20.clone();
        ByteBuffer.wrap(v21).putInt(4, 21);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(v21));
        byte[] trailing = encodeV22(snapshot);
        ByteBuffer.wrap(trailing).putInt(4, 20);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(trailing));
    }

    /** The current encoding without its trailing v16 pause flag and waiver count, which an unpaused round writes as 0. */
    private static byte[] withoutAdmin(byte[] v16) {
        assertEquals(0, ByteBuffer.wrap(v16).getInt(v16.length - 4));
        assertEquals(0, v16[v16.length - ADMIN_TAIL]);
        return java.util.Arrays.copyOf(v16, v16.length - ADMIN_TAIL);
    }

    @Test void schemaFifteenAndEarlierReadNoAdminPauseOrWaiver() throws Exception {
        byte[] v15 = withoutAdmin(schemaSixteenFixture(withTotems(Map.of())));
        ByteBuffer.wrap(v15).putInt(4, 15);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v15));
    }

    /** The current encoding without its v16 tail and v15 quarry count, which snapshots with no camp hunt out write as 0. */
    private static byte[] withoutQuarries(byte[] v16) {
        byte[] v15 = withoutAdmin(v16);
        assertEquals(0, ByteBuffer.wrap(v15).getInt(v15.length - 4));
        return java.util.Arrays.copyOf(v15, v15.length - 4);
    }

    /** The current encoding without its trailing v15 quarry and v14 witch record counts, which empty tables write as 0. */
    private static byte[] withoutWitches(byte[] v15) {
        byte[] v14 = withoutQuarries(v15);
        assertEquals(0, ByteBuffer.wrap(v14).getInt(v14.length - 4));
        return java.util.Arrays.copyOf(v14, v14.length - 4);
    }

    @Test void schemaFourteenAndEarlierReadNoQuarry() throws Exception {
        byte[] v14 = withoutQuarries(schemaSixteenFixture(withTotems(Map.of())));
        ByteBuffer.wrap(v14).putInt(4, 14);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v14));
    }

    @Test void sortiesRoundTripAndOnlyAMonsterOutHuntingKnowsItsQuarry() {
        var hunter = new Participant(VICTIM, "Victim", ParticipantRole.MONSTER_DEPLOYED, true, false,
                10, 0, 2, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 1, Map.of()).withSortie(Sortie.onto(KILLER, 3));
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 1, false);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(VICTIM, hunter, KILLER, killer), false, false, null);
        byte[] bytes = encodeV22(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(new Sortie(java.util.Optional.of(KILLER), 3, true), RoundSnapshotCodec.decode(bytes).participants().get(VICTIM).sortie());
        byte[] v18 = asSchemaEighteen(bytes);
        assertEquals(snapshot, RoundSnapshotCodec.decode(v18));
        // Schema 17 wrote no landing flag: an outing out on its quarry then reads as landed.
        int landingAt = v18.length - ADMIN_TAIL - 1;
        byte[] v17 = new byte[v18.length - 1];
        System.arraycopy(v18, 0, v17, 0, landingAt);
        System.arraycopy(v18, landingAt + 1, v17, landingAt, v18.length - landingAt - 1);
        ByteBuffer.wrap(v17).putInt(4, 17);
        assertEquals(new Sortie(java.util.Optional.of(KILLER), 3), RoundSnapshotCodec.decode(v17).participants().get(VICTIM).sortie());
        // Name the human as the hunter instead: a human is never out on a hunt.
        int idAt = bytes.length - TAIL - (16 + 4 + 1 + 16 + 1);
        ByteBuffer.wrap(bytes).putLong(idAt, KILLER.getMostSignificantBits());
        ByteBuffer.wrap(bytes).putLong(idAt + 8, KILLER.getLeastSignificantBits());
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    /** The current encoding without its trailing v13 hunt-lock count, which lock-free monsters write as 0. */
    private static byte[] withoutHuntLocks(byte[] v13) {
        assertEquals(0, ByteBuffer.wrap(v13).getInt(v13.length - 4));
        return java.util.Arrays.copyOf(v13, v13.length - 4);
    }

    /** The current encoding without its trailing v15, v14, v13 and v11 counts, which empty tables write as 0. */
    private static byte[] withoutThreats(byte[] v15) {
        byte[] v11 = withoutHuntLocks(withoutWitches(v15));
        assertEquals(0, ByteBuffer.wrap(v11).getInt(v11.length - 4));
        return java.util.Arrays.copyOf(v11, v11.length - 4);
    }

    @Test void schemaThirteenAndEarlierReadNoWitchRecord() throws Exception {
        byte[] v13 = withoutWitches(schemaSixteenFixture(withTotems(Map.of())));
        ByteBuffer.wrap(v13).putInt(4, 13);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v13));
    }

    @Test void witchRecordsRoundTripAndRejectUnknownParticipants() {
        var record = WitchRecord.NONE.withGuideSeen().supplied(2, Map.of(ShopOffer.BONUS_CHEST, 1, ShopOffer.BREAD, 2)).withLanded();
        var killer = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false).withWitch(record);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, killer), false, false, null);
        byte[] bytes = encodeV22(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertEquals(record, RoundSnapshotCodec.decode(bytes).participants().get(KILLER).witch());
        int countAt = bytes.length - TAIL - (4 + 4 + 16 + 1 + 4 + 1 + 4 + (4 + "bonusChest".length() + 4) + (4 + "bread".length() + 4));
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
        // The v28 section sits just before the heads' two empty counts: a count, then an id and three coordinates.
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

    @Test void schemaTwentySevenAndEarlierReadNoStronghold() {
        var plain = new Participant(KILLER, "Killer", ParticipantRole.HUMAN_ACTIVE, true, false, 10, 0, 2, false);
        var snapshot = new RoundSnapshot(ROUND, 1, 1, 3, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                900_000, 0, Map.of(KILLER, plain), false, false, null);
        byte[] v27 = asSchemaTwentySeven(asSchemaTwentyEight(asSchemaTwentyNine(asSchemaThirty(asSchemaThirtyOne(RoundSnapshotCodec.encode(snapshot))))));
        assertEquals(27, ByteBuffer.wrap(v27).getInt(4));
        var decoded = RoundSnapshotCodec.decode(v27);
        assertEquals(snapshot, decoded);
        assertEquals(java.util.Optional.empty(), decoded.participants().get(KILLER).strongholdFound());
    }

    /** The current encoding without its trailing v10 loose-totem count, which an empty registry writes as 0. */
    private static byte[] withoutLooseTotems(byte[] v11) {
        byte[] v10 = withoutThreats(v11);
        assertEquals(0, ByteBuffer.wrap(v10).getInt(v10.length - 4));
        return java.util.Arrays.copyOf(v10, v10.length - 4);
    }

    private static final TotemPlace PLACE = new TotemPlace("minecraft:overworld", 1, -2, 3);

    private static LooseTotem byKiller(int life, long at) {
        return new LooseTotem(VICTIM, life, LooseTotem.Source.HUMAN, java.util.Optional.of(KILLER), at, PLACE);
    }

    /** What schema 22 writes after an entry's time when nobody was near it: the place, and no attendance. */
    private static final int PLACE_FIELDS = 4 + PLACE.dimension().length() + 4 + 4 + 4 + 1;

    /** One registered HUMAN entry in the current layout: token, victim, life, source text, killer flag, killer, time, place. */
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
        byte[] bytes = encodeV22(snapshot);
        assertEquals(22, ByteBuffer.wrap(bytes).getInt(4));
        var decoded = RoundSnapshotCodec.decode(bytes);
        assertEquals(snapshot, decoded);
        assertEquals(List.of(low, high, unclaimed), List.copyOf(decoded.looseTotems().keySet()), "Encoded sorted by token");
        var reordered = new java.util.LinkedHashMap<UUID, LooseTotem>();
        reordered.put(unclaimed, totems.get(unclaimed)); reordered.put(low, totems.get(low)); reordered.put(high, totems.get(high));
        assertArrayEquals(bytes, encodeV22(withTotems(reordered)), "Deterministic regardless of insertion order");
    }

    @Test void schemasTenAndElevenStillParseTheirEntriesButDropThemForWantOfAPlace() throws Exception {
        var token = new UUID(1, 0);
        byte[] v12 = withoutHuntLocks(withoutWitches(schemaSixteenFixture(withTotems(Map.of(token, byKiller(2, 700))))));
        // Drop the source text and the killer flag, which schema 12 added between the life and the killer.
        int sourceAt = v12.length - 4 - (HUMAN_ENTRY - PLACE_FIELDS) + 16 + 16 + 4;
        byte[] v11 = new byte[v12.length - (4 + "HUMAN".length() + 1)];
        System.arraycopy(v12, 0, v11, 0, sourceAt);
        System.arraycopy(v12, sourceAt + 4 + "HUMAN".length() + 1, v11, sourceAt, v12.length - sourceAt - (4 + "HUMAN".length() + 1));
        ByteBuffer.wrap(v11).putInt(4, 11);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v11));
    }

    @Test void schemaNineAndEarlierReadAnEmptyRegistry() throws Exception {
        byte[] v9 = withoutLooseTotems(schemaSixteenFixture(withTotems(Map.of())));
        ByteBuffer.wrap(v9).putInt(4, 9);
        var migrated = RoundSnapshotCodec.decode(v9);
        assertTrue(migrated.looseTotems().isEmpty());
        assertEquals(withTotems(Map.of()), migrated);
        assertEquals(RoundSnapshotCodec.SCHEMA, ByteBuffer.wrap(RoundSnapshotCodec.encode(migrated)).getInt(4));
        assertTrue(RoundSnapshotCodec.decode(schemaOneFixtureUnchecked()).looseTotems().isEmpty());
    }

    @Test void schemaTenAndEarlierReadNoThreat() throws Exception {
        byte[] v10 = withoutThreats(schemaSixteenFixture(withTotems(Map.of())));
        ByteBuffer.wrap(v10).putInt(4, 10);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v10));
    }

    @Test void schemaTwelveAndEarlierReadNoHuntLock() throws Exception {
        byte[] v12 = withoutHuntLocks(withoutWitches(schemaSixteenFixture(withTotems(Map.of()))));
        ByteBuffer.wrap(v12).putInt(4, 12);
        assertEquals(withTotems(Map.of()), RoundSnapshotCodec.decode(v12));
    }

    @Test void huntLocksRoundTripDeterministicallyAndRejectCorruption() {
        var first = new java.util.LinkedHashMap<UUID, Long>();
        first.put(new UUID(9, 0), 5_000L); first.put(KILLER, 45_000_000_000L);
        var reordered = new java.util.LinkedHashMap<UUID, Long>();
        reordered.put(KILLER, 45_000_000_000L); reordered.put(new UUID(9, 0), 5_000L);
        var plain = withTotems(Map.of());
        var locked = withLocks(plain, first);
        byte[] bytes = encodeV22(locked);
        assertEquals(locked, RoundSnapshotCodec.decode(bytes));
        assertArrayEquals(bytes, encodeV22(withLocks(plain, reordered)), "Deterministic regardless of insertion order");
        // The last lock's remaining time must stay positive.
        byte[] spent = bytes.clone();
        ByteBuffer.wrap(spent).putLong(spent.length - TAIL - 4 - 4 - 8, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(spent));
        // A holder with no lock is never written.
        byte[] empty = bytes.clone();
        ByteBuffer.wrap(empty).putInt(bytes.length - TAIL - 4 - 4 - 2 * (16 + 8) - 4, 0);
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
        byte[] bytes = encodeV22(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        int idAt = bytes.length - TAIL - 4 - 4 - (16 + 16);
        assertEquals(KILLER.getMostSignificantBits(), ByteBuffer.wrap(bytes).getLong(idAt));
        ByteBuffer.wrap(bytes).putLong(idAt, 99);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void corruptRegistryCountsAndDuplicatesAreRejected() {
        var token = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
        byte[] one = encodeV22(withTotems(Map.of(token, byKiller(1, 5))));
        int countAt = one.length - TAIL - (4 + 4 + HUMAN_ENTRY) - 4 - 4 - 4;
        assertEquals(1, ByteBuffer.wrap(one).getInt(countAt));
        for (int count : new int[]{-1, LooseTotem.MAX_REGISTERED + 1, 2}) {
            byte[] corrupt = one.clone();
            ByteBuffer.wrap(corrupt).putInt(countAt, count);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(count));
        }
        // The same token twice.
        byte[] entry = java.util.Arrays.copyOfRange(one, countAt + 4, one.length);
        byte[] duplicate = java.util.Arrays.copyOf(one, one.length + entry.length);
        System.arraycopy(entry, 0, duplicate, one.length, entry.length);
        ByteBuffer.wrap(duplicate).putInt(countAt, 2);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(duplicate));
        // A negative drop time is not a valid entry either.
        byte[] negative = one.clone();
        ByteBuffer.wrap(negative).putLong(one.length - TAIL - 4 - 4 - 4 - 4 - PLACE_FIELDS - 8, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(negative));
    }

    @Test void theRegistryBoundIsEnforcedOnConstructionToo() {
        var totems = new java.util.LinkedHashMap<UUID, LooseTotem>();
        for (int i = 0; i <= LooseTotem.MAX_REGISTERED; i++) totems.put(new UUID(0, i), byKiller(1, 0));
        assertThrows(IllegalArgumentException.class, () -> withTotems(totems));
    }

    private static byte[] schemaOneFixtureUnchecked() {
        try { return schemaOneFixture(); } catch (Exception impossible) { throw new IllegalStateException(impossible); }
    }

    /** The exact schema-1 wire layout, independent of the current encoder's schema and added fields. */
    private static byte[] schemaOneFixture() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0x48525331); out.writeInt(1);
        uuid(out, ROUND); out.writeLong(4); out.writeLong(123); out.writeLong(7);
        text(out, RulesConfig.defaults().withMode(GameMode.NORMAL).encode());
        text(out, "RUNNING"); text(out, "NO_ONLINE_HUMANS");
        out.writeLong(123_456); out.writeLong(0); out.writeBoolean(true); out.writeBoolean(false);
        out.writeInt(3);
        List<Participant> players = List.of(
                new Participant(ACTIVE, "Active", ParticipantRole.HUMAN_ACTIVE, false, false, 98_765, 25, 3, false),
                new Participant(RESPAWNING, "Dead", ParticipantRole.HUMAN_RESPAWNING, false, false, 1, 0, 1, false),
                new Participant(LOBBY, "Lobby", ParticipantRole.LOBBY, false, false, 0, -1, 0, false));
        for (Participant p : players) {
            uuid(out, p.id()); text(out, p.name()); text(out, p.role().name());
            out.writeBoolean(p.online()); out.writeBoolean(p.ready()); out.writeLong(p.humanNanos());
            out.writeLong(p.joinedAtChallengeNanos()); out.writeInt(p.lifeSequence()); out.writeBoolean(p.revivalEntitled());
        }
        out.writeBoolean(false);
        return bytes.toByteArray();
    }

    private static void uuid(DataOutputStream out, UUID value) throws Exception {
        out.writeLong(value.getMostSignificantBits()); out.writeLong(value.getLeastSignificantBits());
    }

    private static void text(DataOutputStream out, String value) throws Exception {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }
}
