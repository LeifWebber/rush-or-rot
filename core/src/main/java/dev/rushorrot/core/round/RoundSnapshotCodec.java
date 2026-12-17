package dev.rushorrot.core.round;

import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded, deterministic format, never Java object deserialization. Only the current {@link #SCHEMA} is read: any change
 * to the format bumps it, and snapshots written under another version are refused rather than migrated.
 *
 * <p>Of a round's rules only the difficulty belongs to the round and is saved; every other value belongs to the build
 * that reads the snapshot back, so decoding applies the saved difficulty to a base, {@link RulesConfig#defaults()} in
 * production.
 */
public final class RoundSnapshotCodec {
    private static final int MAGIC = 0x48525331;
    /** The one statement of the current version: keep it a literal here, scripts/server-restart.py reads this line. */
    static final int SCHEMA = 42;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PARTICIPANTS = 10_000;
    /**
     * The heads' own allowance on top of {@link #MAX_BYTES}, which bounds everything written before them: no head ever
     * takes room from the rest of a snapshot. At least {@link Trophies#MAX_IN_ROUND} heads of the longest name, epitaph
     * and skin, each with an owner and a skin of its own, and every participant's flag of whether it owns any.
     */
    static final int MAX_TROPHY_BYTES = 8 + Trophies.MAX_IN_ROUND * 2 * (Trophy.MAX_TEXT_BYTES + 512);

    private RoundSnapshotCodec() {}

    public static byte[] encode(RoundSnapshot snapshot) { return encode(snapshot, MAX_BYTES); }

    /**
     * The identity and timing prefix (scripts/server-restart.py reads it without the codec), every participant's whole
     * state in id order, the round's own state, then the heads. {@code limit} is {@link #MAX_BYTES} for everything but
     * a test of what {@link #decode} refuses.
     */
    static byte[] encode(RoundSnapshot snapshot, int limit) {
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeInt(MAGIC); out.writeInt(SCHEMA);
            writeUuid(out, snapshot.roundId());
            out.writeLong(snapshot.sequence()); out.writeLong(snapshot.seed()); out.writeLong(snapshot.version());
            writeText(out, snapshot.rules().difficulty().name());
            writeText(out, snapshot.phase().name()); writeText(out, snapshot.pauseReason().name());
            out.writeLong(snapshot.challengeNanos()); out.writeLong(snapshot.remainingPhaseNanos());
            out.writeBoolean(snapshot.cleanShutdown()); out.writeBoolean(snapshot.timingUncertain());
            if (snapshot.participants().size() > MAX_PARTICIPANTS) throw new IllegalArgumentException("Too many participants in snapshot");
            var participants = snapshot.participants().values().stream().sorted(Comparator.comparing(Participant::id)).toList();
            out.writeInt(participants.size());
            for (Participant p : participants) writeParticipant(out, p);
            // The round's own state; what names participants follows them.
            writeResult(out, snapshot.result());
            out.writeBoolean(snapshot.adminPaused());
            out.writeInt(snapshot.commons().witchTotemStock());
            writeLooseTotems(out, snapshot.commons().looseTotems());
            // The order participants entered play, which the locator bar's colours follow.
            out.writeInt(snapshot.joinOrder().size());
            for (var id : snapshot.joinOrder()) writeUuid(out, id);
            writeNetherFortresses(out, snapshot.commons().netherFortresses());
            writeEndPortals(out, snapshot.commons().endPortals());
            out.flush();
            if (bytes.size() > limit) throw new IllegalArgumentException("Snapshot exceeds size limit");
            // The heads, last and outside that limit, bounded by their number instead.
            int rest = bytes.size();
            writeTrophies(out, participants);
            out.flush();
            if (bytes.size() - rest > MAX_TROPHY_BYTES) throw new IllegalArgumentException("Too many trophies in snapshot");
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Decodes a snapshot onto the production base rules, {@link RulesConfig#defaults()}. */
    public static RoundSnapshot decode(byte[] bytes) { return decode(bytes, RulesConfig.defaults()); }

    /**
     * Decodes a snapshot onto {@code base}: its rules are {@code base} at the saved difficulty. A test whose round runs
     * on variant rules passes the same variant here; production always uses {@link #decode(byte[])}.
     */
    public static RoundSnapshot decode(byte[] bytes, RulesConfig base) {
        Objects.requireNonNull(base, "base");
        if (bytes == null || bytes.length > MAX_BYTES + MAX_TROPHY_BYTES) throw new IllegalArgumentException("Invalid snapshot size");
        try {
            var in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != MAGIC) throw new IOException("Unsupported snapshot format");
            int schema = in.readInt();
            if (schema != SCHEMA) throw new UnsupportedSnapshotSchemaException(schema, SCHEMA);
            UUID id = readUuid(in);
            long sequence = in.readLong(), seed = in.readLong(), version = in.readLong();
            RulesConfig rules = base.withDifficulty(Difficulty.valueOf(readText(in, 64)));
            RoundPhase phase = RoundPhase.valueOf(readText(in, 64));
            PauseReason pause = PauseReason.valueOf(readText(in, 64));
            long challenge = in.readLong(), remaining = in.readLong();
            boolean clean = in.readBoolean(), uncertain = in.readBoolean();
            int count = in.readInt();
            if (count < 0 || count > MAX_PARTICIPANTS) throw new IOException("Invalid participant count");
            var players = new LinkedHashMap<UUID, Participant>();
            for (int i = 0; i < count; i++) {
                Participant p = readParticipant(in);
                if (players.put(p.id(), p) != null) throw new IOException("Duplicate participant UUID");
            }
            RoundResult result = readResult(in);
            boolean adminPaused = in.readBoolean();
            int witchTotemStock = in.readInt();
            if (witchTotemStock < 0) throw new IOException("Invalid witch totem stock");
            var looseTotems = readLooseTotems(in);
            int entered = in.readInt();
            if (entered < 0 || entered > players.size()) throw new IOException("Invalid join order count");
            var joinOrder = new ArrayList<UUID>();
            for (int i = 0; i < entered; i++) joinOrder.add(readUuid(in));
            var netherFortresses = readNetherFortresses(in, players);
            var endPortals = readEndPortals(in, players);
            // The heads come last: the size limit bounds what precedes them, never the heads with it.
            if (bytes.length - in.available() > MAX_BYTES) throw new IOException("Snapshot exceeds size limit");
            if (in.available() > MAX_TROPHY_BYTES) throw new IOException("Too many trophies in snapshot");
            readTrophies(in, players);
            if (in.available() != 0) throw new IOException("Trailing snapshot data");
            if (remaining < 0) throw new IOException("Invalid remaining phase time");
            return new RoundSnapshot(id, sequence, seed, version, rules, phase, pause, challenge, remaining,
                    players, clean, uncertain, result, new RoundCommons(looseTotems, witchTotemStock, endPortals, netherFortresses), adminPaused,
                    joinOrder);
        } catch (UnsupportedSnapshotSchemaException otherVersion) {
            throw otherVersion;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid round snapshot", invalid);
        }
    }

    /**
     * One participant's whole state but its heads, which {@link #writeTrophies} writes after everything else. Each part
     * that is mostly at its default is a presence flag, followed by the part only when it differs from the default.
     * Whether a profile adapter still admits the participant ({@link Participant#entering}) is never stored.
     */
    private static void writeParticipant(DataOutputStream out, Participant p) throws IOException {
        writeUuid(out, p.id()); writeText(out, p.name()); writeText(out, p.role().name());
        out.writeBoolean(p.online()); out.writeBoolean(p.ready());
        out.writeLong(p.humanNanos()); out.writeLong(p.joinedAtChallengeNanos());
        out.writeInt(p.lifeSequence()); out.writeInt(p.revivalCharges());
        writeText(out, p.monsterRole().name());
        out.writeLong(p.monsterCooldownNanos());
        out.writeInt(p.monsterDeploymentSequence());
        writeWallet(out, p.wallet());
        out.writeLong(p.lifeHumanNanos());
        if (present(out, !p.threat().equals(HumanThreat.NONE))) writeThreat(out, p.threat());
        if (present(out, !p.huntLocks().isEmpty())) writeHuntLocks(out, p.huntLocks());
        if (present(out, !p.merchant().equals(MerchantRecord.NONE))) writeMerchant(out, p.merchant());
        if (present(out, !p.sortie().equals(Sortie.NONE))) writeSortie(out, p.sortie());
        out.writeBoolean(p.shelterWaived());
        if (present(out, p.skin() != null)) writeSkin(out, p.skin());
        if (present(out, !p.monsterKills().equals(MonsterKills.NONE))) writeMonsterKills(out, p.monsterKills());
        if (present(out, !p.deeds().equals(Deeds.NONE))) writeDeeds(out, p.deeds());
    }

    /** Field for field the counterpart of {@link #writeParticipant}; a part flagged present must not be its default. */
    private static Participant readParticipant(DataInputStream in) throws IOException {
        UUID id = readUuid(in); String name = readText(in, 256); ParticipantRole role = ParticipantRole.valueOf(readText(in, 64));
        boolean online = in.readBoolean(), ready = in.readBoolean();
        long humanNanos = in.readLong(), joinedAt = in.readLong();
        int lifeSequence = in.readInt(), revivalCharges = in.readInt();
        MonsterRole monsterRole = MonsterRole.valueOf(readText(in, 64));
        long monsterCooldown = in.readLong();
        int deploymentSequence = in.readInt();
        MonsterWallet wallet = readWallet(in);
        long lifeHumanNanos = in.readLong();
        HumanThreat threat = in.readBoolean() ? notDefault(readThreat(in), HumanThreat.NONE, "threat") : HumanThreat.NONE;
        Map<UUID, Long> huntLocks = in.readBoolean() ? readHuntLocks(in) : Map.of();
        MerchantRecord merchant = in.readBoolean() ? notDefault(readMerchant(in), MerchantRecord.NONE, "merchant record") : MerchantRecord.NONE;
        Sortie sortie = in.readBoolean() ? notDefault(readSortie(in), Sortie.NONE, "sortie") : Sortie.NONE;
        boolean shelterWaived = in.readBoolean();
        PlayerSkin skin = in.readBoolean() ? readSkin(in) : null;
        MonsterKills kills = in.readBoolean() ? notDefault(readMonsterKills(in), MonsterKills.NONE, "monster kill tally") : MonsterKills.NONE;
        Deeds deeds = in.readBoolean() ? notDefault(readDeeds(in), Deeds.NONE, "deeds") : Deeds.NONE;
        // Not stored, so left at their defaults: a decoded participant is never entering and holds no trophies.
        var p = Participant.of(id, name, d -> {
            d.role = role; d.online = online; d.ready = ready; d.humanNanos = humanNanos; d.joinedAtChallengeNanos = joinedAt;
            d.lifeSequence = lifeSequence; d.revivalCharges = revivalCharges; d.monsterRole = monsterRole;
            d.monsterCooldownNanos = monsterCooldown; d.monsterDeploymentSequence = deploymentSequence; d.wallet = wallet;
            d.lifeHumanNanos = lifeHumanNanos; d.threat = threat; d.huntLocks = huntLocks; d.merchant = merchant;
            d.sortie = sortie; d.shelterWaived = shelterWaived; d.skin = skin; d.monsterKills = kills; d.deeds = deeds;
        });
        // The participant drops a sortie its role and body cannot hold.
        if (!p.sortie().equals(sortie)) throw new IOException("Sortie the participant cannot hold");
        // It also pays out a coin fund it finds beside a revival totem; no snapshot was written with both.
        if (!p.wallet().equals(wallet)) throw new IOException("A coin fund waiting beside a revival totem");
        return p;
    }

    private static boolean present(DataOutputStream out, boolean present) throws IOException {
        out.writeBoolean(present);
        return present;
    }

    /** A default is written as absent, never as present: a present one is corrupt. */
    private static <T> T notDefault(T value, T absent, String what) throws IOException {
        if (value.equals(absent)) throw new IOException("A " + what + " flagged present holds nothing");
        return value;
    }

    private static void writeThreat(DataOutputStream out, HumanThreat threat) throws IOException {
        out.writeInt(threat.lifeSequence()); out.writeInt(threat.monsterKills());
        out.writeInt(threat.humanKillPoints()); out.writeInt(threat.lockedStars());
        var milestones = threat.milestones().stream().sorted().toList();
        out.writeInt(milestones.size());
        for (String milestone : milestones) writeText(out, milestone);
    }

    private static HumanThreat readThreat(DataInputStream in) throws IOException {
        int life = in.readInt(), kills = in.readInt();
        int points = in.readInt(), lockedStars = in.readInt();
        int count = in.readInt();
        if (count < 0 || count > Bounty.MILESTONES.size()) throw new IOException("Invalid threat milestone count");
        var milestones = new HashSet<String>();
        for (int i = 0; i < count; i++) {
            if (!milestones.add(readText(in, 256))) throw new IOException("Duplicate threat milestone");
        }
        try { return new HumanThreat(life, kills, points, milestones, lockedStars); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid human threat", invalid); }
    }

    /** At least one lock, in id order: none is written as absent. */
    private static void writeHuntLocks(DataOutputStream out, Map<UUID, Long> locks) throws IOException {
        out.writeInt(locks.size());
        for (var lock : locks.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            writeUuid(out, lock.getKey()); out.writeLong(lock.getValue());
        }
    }

    private static Map<UUID, Long> readHuntLocks(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 1 || count > Participant.MAX_HUNT_LOCKS) throw new IOException("Invalid hunt lock count");
        var locks = new LinkedHashMap<UUID, Long>();
        for (int i = 0; i < count; i++) {
            if (locks.put(readUuid(in), in.readLong()) != null) throw new IOException("Duplicate hunt lock");
        }
        return locks;
    }

    private static void writeMerchant(DataOutputStream out, MerchantRecord record) throws IOException {
        out.writeBoolean(record.witchGuideSeen()); out.writeBoolean(record.witchTotemTalk());
        out.writeBoolean(record.traderGuideSeen()); out.writeInt(record.totemSpend());
        out.writeInt(record.supplyLife()); out.writeBoolean(record.landed());
        out.writeInt(record.supply().size());
        for (var offer : ShopOffer.values()) {
            Integer count = record.supply().get(offer);
            if (count != null) { writeText(out, offer.id()); out.writeInt(count); }
        }
    }

    private static MerchantRecord readMerchant(DataInputStream in) throws IOException {
        boolean witchGuide = in.readBoolean(); boolean witchTotem = in.readBoolean(); boolean traderGuide = in.readBoolean();
        int totemSpend = in.readInt();
        int life = in.readInt(); boolean landed = in.readBoolean();
        int count = in.readInt();
        if (count < 0 || count > ShopOffer.values().length) throw new IOException("Invalid revival supply count");
        var supply = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        for (int i = 0; i < count; i++) {
            String id = readText(in, 128); int value = in.readInt();
            if (supply.put(ShopOffer.fromId(id), value) != null) throw new IOException("Duplicate revival supply");
        }
        try { return new MerchantRecord(witchGuide, witchTotem, traderGuide, totemSpend, life, supply, landed); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid merchant record", invalid); }
    }

    /**
     * Whom it is out on, whether that outing is still landing, its reserve arrows, and the stars its quarry fell with;
     * only a sortie with a quarry is written.
     */
    private static void writeSortie(DataOutputStream out, Sortie sortie) throws IOException {
        writeUuid(out, sortie.quarry().orElseThrow());
        out.writeBoolean(sortie.landing());
        if (present(out, sortie.reserve().isPresent())) {
            var reserve = sortie.reserve().orElseThrow();
            out.writeInt(reserve.stock().arrows()); out.writeLong(reserve.stock().atEpochMillis()); out.writeInt(reserve.stars());
        }
        if (present(out, sortie.quarryFell().isPresent())) out.writeInt(sortie.quarryFell().orElseThrow());
    }

    private static Sortie readSortie(DataInputStream in) throws IOException {
        var quarry = readUuid(in);
        boolean landing = in.readBoolean();
        try {
            var reserve = in.readBoolean()
                    ? Optional.of(new Sortie.Reserve(new ArrowReserve(in.readInt(), in.readLong()), in.readInt()))
                    : Optional.<Sortie.Reserve>empty();
            var quarryFell = in.readBoolean() ? Optional.of(in.readInt()) : Optional.<Integer>empty();
            return new Sortie(Optional.of(quarry), landing, reserve, quarryFell);
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid sortie", invalid); }
    }

    /** The skin the participant entered with. */
    private static void writeSkin(DataOutputStream out, PlayerSkin skin) throws IOException {
        writeText(out, skin.value());
        if (present(out, skin.signature() != null)) writeText(out, skin.signature());
    }

    private static PlayerSkin readSkin(DataInputStream in) throws IOException {
        String value = readText(in, PlayerSkin.MAX_BYTES);
        String signature = in.readBoolean() ? readText(in, PlayerSkin.MAX_BYTES) : null;
        return new PlayerSkin(value, signature);
    }

    /** The humans killed while a monster. */
    private static void writeMonsterKills(DataOutputStream out, MonsterKills kills) throws IOException {
        out.writeInt(kills.count()); out.writeLong(kills.lastAtChallengeNanos());
    }

    private static MonsterKills readMonsterKills(DataInputStream in) throws IOException {
        return new MonsterKills(in.readInt(), in.readLong());
    }

    /** The round's deeds (本轮事迹): every deed but the places by id, then the stronghold and the nether fortress reached. */
    private static void writeDeeds(DataOutputStream out, Deeds deeds) throws IOException {
        out.writeInt(deeds.done().size());
        for (var deed : deeds.done()) writeText(out, deed.id());
        if (present(out, deeds.stronghold() != null)) writePlace(out, deeds.stronghold());
        if (present(out, deeds.fortress() != null)) writePlace(out, deeds.fortress());
    }

    private static Deeds readDeeds(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > Deed.values().length) throw new IOException("Invalid deed count");
        var done = java.util.EnumSet.noneOf(Deed.class);
        for (int i = 0; i < count; i++) {
            if (!done.add(Deed.fromId(readText(in, 64)))) throw new IOException("Duplicate deed");
        }
        StructurePlace stronghold = in.readBoolean() ? readPlace(in) : null;
        StructurePlace fortress = in.readBoolean() ? readPlace(in) : null;
        return new Deeds(done, stronghold, fortress);
    }

    private static void writePlace(DataOutputStream out, StructurePlace place) throws IOException {
        out.writeInt(place.x()); out.writeInt(place.y()); out.writeInt(place.z());
    }

    private static StructurePlace readPlace(DataInputStream in) throws IOException {
        return new StructurePlace(in.readInt(), in.readInt(), in.readInt());
    }

    private static void writeResult(DataOutputStream out, RoundResult result) throws IOException {
        if (!present(out, result != null)) return;
        writeText(out, result.kind().name());
        if (present(out, result.winner() != null)) writeUuid(out, result.winner());
        writeText(out, result.reason());
    }

    private static RoundResult readResult(DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        RoundResult.Kind kind = RoundResult.Kind.valueOf(readText(in, 64));
        UUID winner = in.readBoolean() ? readUuid(in) : null;
        return new RoundResult(kind, winner, readText(in, 4096));
    }

    /** By token: who dropped it and how, where it lies, and when someone was last near it once it expired. */
    private static void writeLooseTotems(DataOutputStream out, Map<UUID, LooseTotem> totems) throws IOException {
        if (totems.size() > LooseTotem.MAX_REGISTERED) throw new IllegalArgumentException("Too many loose totems in snapshot");
        out.writeInt(totems.size());
        for (var entry : totems.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            LooseTotem totem = entry.getValue();
            writeUuid(out, entry.getKey()); writeUuid(out, totem.victim()); out.writeInt(totem.victimLife());
            writeText(out, totem.source().name());
            if (present(out, totem.killer().isPresent())) writeUuid(out, totem.killer().get());
            out.writeLong(totem.droppedAtChallengeNanos());
            writeText(out, totem.place().dimension());
            out.writeInt(totem.place().x()); out.writeInt(totem.place().y()); out.writeInt(totem.place().z());
            if (present(out, totem.attendedAtChallengeNanos().isPresent())) out.writeLong(totem.attendedAtChallengeNanos().getAsLong());
        }
    }

    private static Map<UUID, LooseTotem> readLooseTotems(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > LooseTotem.MAX_REGISTERED) throw new IOException("Invalid loose totem count");
        var totems = new LinkedHashMap<UUID, LooseTotem>();
        for (int i = 0; i < count; i++) {
            UUID token = readUuid(in); UUID victim = readUuid(in); int victimLife = in.readInt();
            LooseTotem.Source source = LooseTotem.Source.valueOf(readText(in, 64));
            Optional<UUID> killer = in.readBoolean() ? Optional.of(readUuid(in)) : Optional.empty();
            long droppedAt = in.readLong();
            var place = new TotemPlace(readText(in, TotemPlace.MAX_DIMENSION_LENGTH * 4), in.readInt(), in.readInt(), in.readInt());
            var attended = in.readBoolean() ? OptionalLong.of(in.readLong()) : OptionalLong.empty();
            var totem = new LooseTotem(victim, victimLife, source, killer, droppedAt, place, attended);
            if (totems.put(token, totem) != null) throw new IOException("Duplicate loose totem token");
        }
        return totems;
    }

    /**
     * The discovered nether fortresses in discovery order (start chunk, anchor, discoverer, discovery time, revealed),
     * then the broken spawners, sorted.
     */
    private static void writeNetherFortresses(DataOutputStream out, NetherFortresses state) throws IOException {
        out.writeInt(state.fortresses().size());
        for (var entry : state.fortresses().entrySet()) {
            var start = entry.getKey(); var fortress = entry.getValue();
            out.writeInt(start.chunkX()); out.writeInt(start.chunkZ());
            writePlace(out, fortress.anchor());
            writeUuid(out, fortress.discoverer());
            out.writeLong(fortress.discoveredNanos());
            out.writeBoolean(fortress.revealed());
        }
        out.writeInt(state.brokenSpawners().size());
        for (var place : state.brokenSpawners()) writePlace(out, place);
    }

    /** Discoverers must be participants and each fortress and spawner appear once; constructors check the rest. */
    private static NetherFortresses readNetherFortresses(DataInputStream in, Map<UUID, Participant> players) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > NetherFortresses.MAX_FORTRESSES) throw new IOException("Invalid nether fortress count");
        var fortresses = new LinkedHashMap<NetherFortresses.Start, NetherFortresses.Fortress>();
        for (int i = 0; i < count; i++) {
            var start = new NetherFortresses.Start(in.readInt(), in.readInt());
            var anchor = readPlace(in);
            UUID discoverer = readUuid(in);
            if (!players.containsKey(discoverer)) throw new IOException("Nether fortress discoverer unknown");
            var fortress = new NetherFortresses.Fortress(anchor, discoverer, in.readLong(), in.readBoolean());
            if (fortresses.put(start, fortress) != null) throw new IOException("Duplicate nether fortress");
        }
        int broken = in.readInt();
        if (broken < 0 || broken > NetherFortresses.MAX_BROKEN_SPAWNERS) throw new IOException("Invalid broken spawner count");
        var spawners = new HashSet<StructurePlace>();
        for (int i = 0; i < broken; i++) if (!spawners.add(readPlace(in))) throw new IOException("Duplicate broken spawner");
        return new NetherFortresses(fortresses, spawners);
    }

    /**
     * Since when the End is occupied, who is counted in it, who is awaited back after a restart, then the End portals
     * counting down or revealed, by place.
     */
    private static void writeEndPortals(DataOutputStream out, EndPortals portals) throws IOException {
        if (present(out, portals.occupiedSince().isPresent())) out.writeLong(portals.occupiedSince().getAsLong());
        for (var ids : List.of(portals.occupants(), portals.unconfirmed())) {
            out.writeInt(ids.size());
            for (var id : ids) writeUuid(out, id); // Sorted.
        }
        out.writeInt(portals.portals().size());
        for (var entry : portals.portals().entrySet()) { // Sorted by place.
            var place = entry.getKey(); var portal = entry.getValue();
            out.writeInt(place.x()); out.writeInt(place.y()); out.writeInt(place.z());
            out.writeBoolean(portal.revealed()); out.writeLong(portal.sinceNanos());
            out.writeInt(portal.entrants().size());
            for (var id : portal.entrants()) writeUuid(out, id); // Sorted.
        }
    }

    /** Occupants, the awaited and entrants must be participants, each at most once per set; constructors check the rest. */
    private static EndPortals readEndPortals(DataInputStream in, Map<UUID, Participant> players) throws IOException {
        var occupied = in.readBoolean() ? OptionalLong.of(in.readLong()) : OptionalLong.empty();
        var occupants = readParticipantIds(in, players);
        var unconfirmed = readParticipantIds(in, players);
        int count = in.readInt();
        if (count < 0 || count > EndPortals.MAX_PORTALS) throw new IOException("Invalid End portal count");
        var portals = new LinkedHashMap<EndPortalPlace, EndPortals.Portal>();
        for (int i = 0; i < count; i++) {
            var place = new EndPortalPlace(in.readInt(), in.readInt(), in.readInt());
            boolean revealed = in.readBoolean();
            long since = in.readLong();
            int entrants = in.readInt();
            if (entrants < 0 || entrants > players.size()) throw new IOException("Invalid End portal entrant count");
            var ids = new HashSet<UUID>();
            for (int j = 0; j < entrants; j++) {
                UUID id = readUuid(in);
                if (!players.containsKey(id) || !ids.add(id)) throw new IOException("End portal entrant unknown or repeated");
            }
            if (portals.put(place, new EndPortals.Portal(revealed, since, ids)) != null) throw new IOException("Duplicate End portal");
        }
        return new EndPortals(portals, occupied, occupants, unconfirmed);
    }

    /** A count, then that many distinct ids of participants. */
    private static Set<UUID> readParticipantIds(DataInputStream in, Map<UUID, Participant> players) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > players.size()) throw new IOException("Invalid End occupant count");
        var ids = new HashSet<UUID>();
        for (int i = 0; i < count; i++) {
            UUID id = readUuid(in);
            if (!players.containsKey(id) || !ids.add(id)) throw new IOException("End occupant unknown or repeated");
        }
        return ids;
    }

    /**
     * Each skin once, then for every participant, in the order written above, whether it owns heads and, if so, its
     * heads naming their skin by its index. Written after everything else, under {@link #MAX_TROPHY_BYTES}.
     */
    private static void writeTrophies(DataOutputStream out, List<Participant> participants) throws IOException {
        var skins = new LinkedHashMap<String, Integer>();
        for (Participant p : participants) {
            for (var trophy : p.trophies().held()) skins.putIfAbsent(trophy.skin(), skins.size());
            for (var trophy : p.trophies().carried()) skins.putIfAbsent(trophy.skin(), skins.size());
        }
        out.writeInt(skins.size());
        for (String skin : skins.keySet()) writeText(out, skin);
        for (Participant p : participants) {
            var trophies = p.trophies();
            if (!present(out, !trophies.equals(Trophies.NONE))) continue;
            writeTrophyList(out, trophies.held(), skins);
            out.writeInt(trophies.carriedLife());
            writeTrophyList(out, trophies.carried(), skins);
        }
    }

    private static void writeTrophyList(DataOutputStream out, List<Trophy> trophies, Map<String, Integer> skins) throws IOException {
        out.writeInt(trophies.size());
        for (Trophy trophy : trophies) {
            writeUuid(out, trophy.id()); writeUuid(out, trophy.victim()); writeText(out, trophy.victimName());
            out.writeInt(trophy.stars()); writeText(out, trophy.dimension()); out.writeLong(trophy.challengeNanos());
            writeText(out, trophy.epitaph()); out.writeInt(skins.get(trophy.skin()));
        }
    }

    /** Gives each of {@code players}, in the order they were read, the heads written for it. */
    private static void readTrophies(DataInputStream in, LinkedHashMap<UUID, Participant> players) throws IOException {
        int skinCount = in.readInt();
        if (skinCount < 0 || skinCount > Trophies.MAX_IN_ROUND) throw new IOException("Invalid trophy skin count");
        var skins = new ArrayList<String>();
        for (int i = 0; i < skinCount; i++) skins.add(readText(in, Trophy.MAX_TEXT_BYTES));
        var ids = new HashSet<UUID>();
        for (var entry : players.entrySet()) {
            if (!in.readBoolean()) continue;
            var held = readTrophyList(in, skins, ids);
            int life = in.readInt();
            var carried = readTrophyList(in, skins, ids);
            Trophies trophies;
            try { trophies = new Trophies(held, life, carried); }
            catch (IllegalArgumentException invalid) { throw new IOException("Invalid trophies", invalid); }
            entry.setValue(entry.getValue().withTrophies(notDefault(trophies, Trophies.NONE, "set of heads")));
        }
    }

    /** {@code ids} collects every head of the round: none may appear twice, and their number is bounded. */
    private static List<Trophy> readTrophyList(DataInputStream in, List<String> skins, Set<UUID> ids) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > Trophies.MAX_IN_ROUND - ids.size()) throw new IOException("Invalid trophy count");
        var trophies = new ArrayList<Trophy>();
        for (int i = 0; i < count; i++) {
            UUID id = readUuid(in), victim = readUuid(in);
            String name = readText(in, 256);
            int stars = in.readInt();
            String dimension = readText(in, 64);
            long time = in.readLong();
            String epitaph = readText(in, Trophy.MAX_TEXT_BYTES);
            int skin = in.readInt();
            if (skin < 0 || skin >= skins.size()) throw new IOException("Invalid trophy skin index");
            if (!ids.add(id)) throw new IOException("Duplicate trophy");
            try { trophies.add(new Trophy(id, victim, name, stars, dimension, time, epitaph, skins.get(skin))); }
            catch (IllegalArgumentException invalid) { throw new IOException("Invalid trophy", invalid); }
        }
        return trophies;
    }

    private static void writeWallet(DataOutputStream out, MonsterWallet wallet) throws IOException {
        out.writeInt(wallet.coins()); out.writeBoolean(wallet.roleChosen());
        out.writeInt(wallet.nextGearSerial());
        for (var counts : java.util.List.of(wallet.bought(), wallet.order(), wallet.active(), wallet.stored())) {
            out.writeInt(counts.size());
            for (var offer : ShopOffer.values()) {
                Integer count = counts.get(offer);
                if (count != null) { writeText(out, offer.id()); out.writeInt(count); }
            }
        }
        for (var pieces : java.util.List.of(wallet.gear(), wallet.activeGear())) {
            out.writeInt(pieces.size());
            for (var piece : pieces) {
                out.writeInt(piece.serial()); writeText(out, piece.slot().name());
                int roles = 0;
                for (var role : piece.roles()) roles |= 1 << role.ordinal();
                out.writeInt(roles); writeText(out, piece.item());
                out.writeInt(piece.paid());
                out.writeByte(gearStateCode(piece.state()));
            }
        }
        writeCredits(out, wallet.sortieDamage());
        writeText(out, wallet.parked());
        out.writeByte(ticketCode(wallet.creeperTicket()));
        out.writeLong(wallet.sortieInvestment());
        out.writeInt(wallet.emeralds());
        out.writeInt(wallet.parkedGear());
        writeCredits(out, wallet.sortieGather());
        var dues = wallet.dues();
        out.writeByte(dues.stars()); out.writeInt(dues.starterCoins()); out.writeInt(dues.starterEmeralds());
        out.writeInt(dues.spent()); out.writeInt(dues.rebated());
    }

    private static void writeCredits(DataOutputStream out, java.util.Map<UUID, MonsterWallet.DamageCredit> credits) throws IOException {
        out.writeInt(credits.size());
        for (var entry : credits.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList()) {
            writeUuid(out, entry.getKey());
            out.writeLong(entry.getValue().countedMilli()); out.writeLong(entry.getValue().weightedMilli());
            out.writeInt(entry.getValue().paid());
        }
    }

    private static java.util.Map<UUID, MonsterWallet.DamageCredit> readCredits(DataInputStream in) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > MonsterWallet.MAX_DAMAGE_VICTIMS) throw new IOException("Invalid damage credit count");
        var credits = new LinkedHashMap<UUID, MonsterWallet.DamageCredit>();
        for (int i = 0; i < size; i++) {
            UUID victim = readUuid(in);
            if (credits.put(victim, new MonsterWallet.DamageCredit(in.readLong(), in.readLong(), in.readInt())) != null) {
                throw new IOException("Duplicate damage credit");
            }
        }
        return credits;
    }

    /** A gear piece's stable stored state code, independent of the enum's declaration order. */
    private static int gearStateCode(MonsterWallet.GearState state) {
        return switch (state) { case WORN -> 0; case CARRIED -> 1; case STORED -> 2; };
    }

    private static MonsterWallet.GearState gearState(byte code) throws IOException {
        return switch (code) {
            case 0 -> MonsterWallet.GearState.WORN;
            case 1 -> MonsterWallet.GearState.CARRIED;
            case 2 -> MonsterWallet.GearState.STORED;
            default -> throw new IOException("Invalid gear state");
        };
    }

    private static MonsterWallet readWallet(DataInputStream in) throws IOException {
        int coins = in.readInt();
        boolean chosen = in.readBoolean();
        int serial = in.readInt();
        var counts = new java.util.ArrayList<java.util.Map<ShopOffer, Integer>>();
        for (int map = 0; map < 4; map++) {
            int size = in.readInt();
            if (size < 0 || size > ShopOffer.values().length) throw new IOException("Invalid offer count");
            var values = new java.util.EnumMap<ShopOffer, Integer>(ShopOffer.class);
            for (int i = 0; i < size; i++) {
                String id = readText(in, 128); int value = in.readInt();
                if (values.put(ShopOffer.fromId(id), value) != null) throw new IOException("Duplicate offer");
            }
            counts.add(values);
        }
        var gear = new java.util.ArrayList<java.util.List<MonsterWallet.GearPiece>>();
        for (int list = 0; list < 2; list++) {
            int size = in.readInt();
            if (size < 0 || size > MonsterWallet.MAX_GEAR_RECORDS) throw new IOException("Invalid gear count");
            var pieces = new java.util.ArrayList<MonsterWallet.GearPiece>();
            for (int i = 0; i < size; i++) {
                int pieceSerial = in.readInt();
                var slot = MonsterWallet.GearSlot.valueOf(readText(in, 64));
                int mask = in.readInt();
                var roles = java.util.EnumSet.noneOf(MonsterRole.class);
                for (var role : MonsterRole.values()) if ((mask & 1 << role.ordinal()) != 0) roles.add(role);
                String item = readText(in, MonsterWallet.MAX_GEAR_TEXT * 4);
                int paid = in.readInt();
                var state = gearState(in.readByte());
                if (state == MonsterWallet.GearState.WORN && !slot.armor()) throw new IOException("A worn weapon");
                pieces.add(new MonsterWallet.GearPiece(pieceSerial, slot, roles, item, paid, state));
            }
            var wornSlots = java.util.EnumSet.noneOf(MonsterWallet.GearSlot.class);
            for (var piece : pieces) if (piece.worn() && !wornSlots.add(piece.slot())) throw new IOException("Two worn pieces in one slot");
            gear.add(pieces);
        }
        var damage = readCredits(in);
        String parked = readText(in, MonsterWallet.MAX_PARKED_TEXT * 4);
        CreeperTicket ticket = ticket(in.readByte());
        long investment = in.readLong();
        int emeralds = in.readInt();
        int parkedGear = in.readInt();
        var gathered = readCredits(in);
        MonsterWallet.Dues dues;
        try { dues = new MonsterWallet.Dues(in.readByte(), in.readInt(), in.readInt(), in.readInt(), in.readInt()); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid merchant dues", invalid); }
        return new MonsterWallet(coins, chosen, counts.get(0), counts.get(1), counts.get(2),
                gear.get(0), gear.get(1), serial, damage, parked, parkedGear, ticket, investment, emeralds, gathered, counts.get(3),
                dues);
    }

    /** A creeper ticket's stable stored code, independent of the enum's declaration order. */
    private static int ticketCode(CreeperTicket ticket) {
        return switch (ticket) { case NONE -> 0; case PLAIN -> 1; case CHARGED -> 2; };
    }

    private static CreeperTicket ticket(int code) throws IOException {
        return switch (code) {
            case 0 -> CreeperTicket.NONE;
            case 1 -> CreeperTicket.PLAIN;
            case 2 -> CreeperTicket.CHARGED;
            default -> throw new IOException("Invalid creeper ticket");
        };
    }

    private static void writeUuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException { return new UUID(in.readLong(), in.readLong()); }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length); out.write(bytes);
    }

    private static String readText(DataInputStream in, int maxBytes) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > maxBytes || length > in.available()) throw new IOException("Invalid text length");
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(in.readNBytes(length))).toString();
    }
}
