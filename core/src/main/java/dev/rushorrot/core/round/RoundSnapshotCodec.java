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
import java.util.LinkedHashMap;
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
    static final int SCHEMA = 33;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_PARTICIPANTS = 10_000;
    /**
     * The heads' own allowance on top of {@link #MAX_BYTES}, which bounds everything written before them: no head ever
     * takes room from the rest of a snapshot. At least {@link Trophies#MAX_IN_ROUND} heads of the longest name, epitaph
     * and skin, each with an owner and a skin of its own.
     */
    static final int MAX_TROPHY_BYTES = 8 + Trophies.MAX_IN_ROUND * 2 * (Trophy.MAX_TEXT_BYTES + 512);

    private RoundSnapshotCodec() {}

    public static byte[] encode(RoundSnapshot snapshot) { return encode(snapshot, MAX_BYTES); }

    /** {@code limit} is {@link #MAX_BYTES} for everything but a test of what {@link #decode} refuses. */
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
            out.writeInt(snapshot.participants().size());
            for (var entry : snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList()) {
                Participant p = entry.getValue();
                writeUuid(out, p.id()); writeText(out, p.name()); writeText(out, p.role().name());
                out.writeBoolean(p.online()); out.writeBoolean(p.ready()); out.writeLong(p.humanNanos());
                out.writeLong(p.joinedAtChallengeNanos()); out.writeInt(p.lifeSequence()); out.writeInt(p.revivalCharges());
                writeText(out, p.monsterRole().name());
                out.writeLong(p.monsterCooldownNanos()); out.writeInt(p.monsterDeploymentSequence());
                out.writeInt(p.monsterSkillReadyAtMillis().size());
                for (var skill : MonsterSkill.values()) {
                    Long readyAt = p.monsterSkillReadyAtMillis().get(skill);
                    if (readyAt != null) { writeText(out, skill.id()); out.writeLong(readyAt); }
                }
                writeWallet(out, p.wallet());
                out.writeLong(p.lifeHumanNanos());
            }
            out.writeBoolean(snapshot.result() != null);
            if (snapshot.result() != null) {
                writeText(out, snapshot.result().kind().name());
                out.writeBoolean(snapshot.result().winner() != null);
                if (snapshot.result().winner() != null) writeUuid(out, snapshot.result().winner());
                writeText(out, snapshot.result().reason());
            }
            if (snapshot.commons().looseTotems().size() > LooseTotem.MAX_REGISTERED) throw new IllegalArgumentException("Too many loose totems in snapshot");
            out.writeInt(snapshot.commons().looseTotems().size());
            for (var entry : snapshot.commons().looseTotems().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList()) {
                LooseTotem totem = entry.getValue();
                writeUuid(out, entry.getKey()); writeUuid(out, totem.victim()); out.writeInt(totem.victimLife());
                writeText(out, totem.source().name());
                out.writeBoolean(totem.killer().isPresent());
                if (totem.killer().isPresent()) writeUuid(out, totem.killer().get());
                out.writeLong(totem.droppedAtChallengeNanos());
                // Where it lies, and when someone was last near it once it expired.
                writeText(out, totem.place().dimension());
                out.writeInt(totem.place().x()); out.writeInt(totem.place().y()); out.writeInt(totem.place().z());
                out.writeBoolean(totem.attendedAtChallengeNanos().isPresent());
                if (totem.attendedAtChallengeNanos().isPresent()) out.writeLong(totem.attendedAtChallengeNanos().getAsLong());
            }
            // Only lives that have shown some threat are written.
            var threats = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getValue().threat().equals(HumanThreat.NONE)).toList();
            out.writeInt(threats.size());
            for (var entry : threats) { writeUuid(out, entry.getKey()); writeThreat(out, entry.getValue().threat()); }
            // Only monsters holding a defeat's lock are written, after the threats.
            var locked = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getValue().huntLocks().isEmpty()).toList();
            out.writeInt(locked.size());
            for (var entry : locked) {
                writeUuid(out, entry.getKey());
                var locks = entry.getValue().huntLocks().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey()).toList();
                out.writeInt(locks.size());
                for (var lock : locks) { writeUuid(out, lock.getKey()); out.writeLong(lock.getValue()); }
            }
            // Only players the witch remembers anything of; what earlier lives spent is written further on.
            var witches = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getValue().witch().withSpent(0).equals(WitchRecord.NONE)).toList();
            out.writeInt(witches.size());
            for (var entry : witches) { writeUuid(out, entry.getKey()); writeWitch(out, entry.getValue().witch()); }
            // Each monster's personal hunt, whom it is out on and its tier, or a paused one's tier.
            var hunts = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getValue().sortie().equals(Sortie.NONE)).toList();
            out.writeInt(hunts.size());
            for (var entry : hunts) {
                writeUuid(out, entry.getKey());
                var sortie = entry.getValue().sortie();
                out.writeInt(sortie.tier());
                out.writeBoolean(sortie.quarry().isPresent());
                // Whether an outing out on its quarry is still landing.
                if (sortie.quarry().isPresent()) { writeUuid(out, sortie.quarry().get()); out.writeBoolean(sortie.landing()); }
            }
            // An administrator's pause, then the lives whose 初入荒野 an administrator ended.
            out.writeBoolean(snapshot.adminPaused());
            var waived = snapshot.participants().keySet().stream().sorted()
                    .filter(id -> snapshot.participants().get(id).shelterWaived()).toList();
            out.writeInt(waived.size());
            for (var id : waived) writeUuid(out, id);
            // The witch's stock of returned totems, still within that limit.
            out.writeInt(snapshot.commons().witchTotemStock());
            // The order participants entered play, which the locator bar's colours follow.
            out.writeInt(snapshot.joinOrder().size());
            for (var id : snapshot.joinOrder()) writeUuid(out, id);
            // The skins participants entered with, then the humans each killed while a monster.
            var skinned = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> entry.getValue().skin() != null).toList();
            out.writeInt(skinned.size());
            for (var entry : skinned) {
                var skin = entry.getValue().skin();
                writeUuid(out, entry.getKey()); writeText(out, skin.value());
                out.writeBoolean(skin.signature() != null);
                if (skin.signature() != null) writeText(out, skin.signature());
            }
            var hunters = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> !entry.getValue().monsterKills().equals(MonsterKills.NONE)).toList();
            out.writeInt(hunters.size());
            for (var entry : hunters) {
                writeUuid(out, entry.getKey());
                out.writeInt(entry.getValue().monsterKills().count()); out.writeLong(entry.getValue().monsterKills().lastAtChallengeNanos());
            }
            // What each life's kills of other humans scored, completing the threat written above.
            var slayers = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> entry.getValue().threat().humanKillPoints() > 0).toList();
            out.writeInt(slayers.size());
            for (var entry : slayers) { writeUuid(out, entry.getKey()); out.writeInt(entry.getValue().threat().humanKillPoints()); }
            // The bounties an administrator locked, completing the threat written above.
            var locks = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> entry.getValue().threat().locked()).toList();
            out.writeInt(locks.size());
            for (var entry : locks) { writeUuid(out, entry.getKey()); out.writeInt(entry.getValue().threat().lockedStars()); }
            // The stronghold each participant found this round.
            var finders = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> entry.getValue().stronghold() != null).toList();
            out.writeInt(finders.size());
            for (var entry : finders) {
                writeUuid(out, entry.getKey());
                var place = entry.getValue().stronghold();
                out.writeInt(place.x()); out.writeInt(place.y()); out.writeInt(place.z());
            }
            // What earlier monster lives spent toward the witch's totem trade, completing the witch records.
            var banked = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .filter(entry -> entry.getValue().witch().spent() > 0).toList();
            out.writeInt(banked.size());
            for (var entry : banked) { writeUuid(out, entry.getKey()); out.writeInt(entry.getValue().witch().spent()); }
            // Since when the End is occupied, who is counted in it, who is awaited back after a restart, then the
            // End portals counting down or revealed, by place.
            writeEndPortals(out, snapshot.commons().endPortals());
            out.flush();
            if (bytes.size() > limit) throw new IllegalArgumentException("Snapshot exceeds size limit");
            // The heads, last and outside that limit, bounded by their number instead.
            int rest = bytes.size();
            writeTrophies(out, snapshot);
            out.flush();
            if (bytes.size() - rest > MAX_TROPHY_BYTES) throw new IllegalArgumentException("Too many trophies in snapshot");
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void writeEndPortals(DataOutputStream out, EndPortals portals) throws IOException {
        out.writeBoolean(portals.occupiedSince().isPresent());
        if (portals.occupiedSince().isPresent()) out.writeLong(portals.occupiedSince().getAsLong());
        for (var ids : java.util.List.of(portals.occupants(), portals.unconfirmed())) {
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
    private static EndPortals readEndPortals(DataInputStream in, java.util.Map<UUID, Participant> players) throws IOException {
        var occupied = in.readBoolean() ? java.util.OptionalLong.of(in.readLong()) : java.util.OptionalLong.empty();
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
            var ids = new java.util.HashSet<UUID>();
            for (int j = 0; j < entrants; j++) {
                UUID id = readUuid(in);
                if (!players.containsKey(id) || !ids.add(id)) throw new IOException("End portal entrant unknown or repeated");
            }
            if (portals.put(place, new EndPortals.Portal(revealed, since, ids)) != null) throw new IOException("Duplicate End portal");
        }
        return new EndPortals(portals, occupied, occupants, unconfirmed);
    }

    /** A count, then that many distinct ids of participants. */
    private static java.util.Set<UUID> readParticipantIds(DataInputStream in, java.util.Map<UUID, Participant> players) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > players.size()) throw new IOException("Invalid End occupant count");
        var ids = new java.util.HashSet<UUID>();
        for (int i = 0; i < count; i++) {
            UUID id = readUuid(in);
            if (!players.containsKey(id) || !ids.add(id)) throw new IOException("End occupant unknown or repeated");
        }
        return ids;
    }

    private static void writeThreat(DataOutputStream out, HumanThreat threat) throws IOException {
        out.writeInt(threat.lifeSequence()); out.writeInt(threat.monsterKills());
        var milestones = threat.milestones().stream().sorted().toList();
        out.writeInt(milestones.size());
        for (String milestone : milestones) writeText(out, milestone);
    }

    private static void writeWitch(DataOutputStream out, WitchRecord witch) throws IOException {
        out.writeBoolean(witch.guideSeen()); out.writeInt(witch.supplyLife()); out.writeBoolean(witch.landed());
        out.writeInt(witch.supply().size());
        for (var offer : ShopOffer.values()) {
            Integer count = witch.supply().get(offer);
            if (count != null) { writeText(out, offer.id()); out.writeInt(count); }
        }
    }

    private static WitchRecord readWitch(DataInputStream in) throws IOException {
        boolean seen = in.readBoolean(); int life = in.readInt(); boolean landed = in.readBoolean();
        int count = in.readInt();
        if (count < 0 || count > ShopOffer.values().length) throw new IOException("Invalid revival supply count");
        var supply = new java.util.EnumMap<ShopOffer, Integer>(ShopOffer.class);
        for (int i = 0; i < count; i++) {
            String id = readText(in, 128); int value = in.readInt();
            if (supply.put(ShopOffer.fromId(id), value) != null) throw new IOException("Duplicate revival supply");
        }
        try { return new WitchRecord(seen, life, supply, landed, 0); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid witch record", invalid); }
    }

    /** Each skin once, then the heads of every participant that owns any, naming their skin by its index. */
    private static void writeTrophies(DataOutputStream out, RoundSnapshot snapshot) throws IOException {
        var owners = snapshot.participants().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                .filter(entry -> !entry.getValue().trophies().equals(Trophies.NONE)).toList();
        var skins = new LinkedHashMap<String, Integer>();
        for (var entry : owners) {
            var trophies = entry.getValue().trophies();
            for (var trophy : trophies.held()) skins.putIfAbsent(trophy.skin(), skins.size());
            for (var trophy : trophies.carried()) skins.putIfAbsent(trophy.skin(), skins.size());
        }
        out.writeInt(skins.size());
        for (String skin : skins.keySet()) writeText(out, skin);
        out.writeInt(owners.size());
        for (var entry : owners) {
            var trophies = entry.getValue().trophies();
            writeUuid(out, entry.getKey());
            writeTrophyList(out, trophies.held(), skins);
            out.writeInt(trophies.carriedLife());
            writeTrophyList(out, trophies.carried(), skins);
        }
    }

    private static void writeTrophyList(DataOutputStream out, java.util.List<Trophy> trophies,
                                        java.util.Map<String, Integer> skins) throws IOException {
        out.writeInt(trophies.size());
        for (Trophy trophy : trophies) {
            writeUuid(out, trophy.id()); writeUuid(out, trophy.victim()); writeText(out, trophy.victimName());
            out.writeInt(trophy.stars()); writeText(out, trophy.dimension()); out.writeLong(trophy.challengeNanos());
            writeText(out, trophy.epitaph()); out.writeInt(skins.get(trophy.skin()));
        }
    }

    private static void readTrophies(DataInputStream in, java.util.Map<UUID, Participant> players) throws IOException {
        int skinCount = in.readInt();
        if (skinCount < 0 || skinCount > Trophies.MAX_IN_ROUND) throw new IOException("Invalid trophy skin count");
        var skins = new java.util.ArrayList<String>();
        for (int i = 0; i < skinCount; i++) skins.add(readText(in, Trophy.MAX_TEXT_BYTES));
        int owners = in.readInt();
        if (owners < 0 || owners > players.size()) throw new IOException("Invalid trophy owner count");
        var seen = new java.util.HashSet<UUID>();
        var ids = new java.util.HashSet<UUID>();
        for (int i = 0; i < owners; i++) {
            UUID playerId = readUuid(in);
            Participant p = players.get(playerId);
            if (p == null || !seen.add(playerId)) throw new IOException("Trophies for an unknown or repeated participant");
            var held = readTrophyList(in, skins, ids);
            int life = in.readInt();
            var carried = readTrophyList(in, skins, ids);
            Trophies trophies;
            try { trophies = new Trophies(held, life, carried); }
            catch (IllegalArgumentException invalid) { throw new IOException("Invalid trophies", invalid); }
            if (trophies.equals(Trophies.NONE)) throw new IOException("Trophies of a participant that owns none");
            players.put(playerId, p.withTrophies(trophies));
        }
    }

    /** {@code ids} collects every head of the round: none may appear twice, and their number is bounded. */
    private static java.util.List<Trophy> readTrophyList(DataInputStream in, java.util.List<String> skins,
                                                         java.util.Set<UUID> ids) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > Trophies.MAX_IN_ROUND - ids.size()) throw new IOException("Invalid trophy count");
        var trophies = new java.util.ArrayList<Trophy>();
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

    private static HumanThreat readThreat(DataInputStream in) throws IOException {
        int life = in.readInt(), kills = in.readInt();
        int count = in.readInt();
        if (count < 0 || count > Bounty.MILESTONES.size()) throw new IOException("Invalid threat milestone count");
        var milestones = new java.util.HashSet<String>();
        for (int i = 0; i < count; i++) {
            if (!milestones.add(readText(in, 256))) throw new IOException("Duplicate threat milestone");
        }
        try { return new HumanThreat(life, kills, 0, milestones); }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid human threat", invalid); }
    }

    /** Decodes a snapshot onto the production base rules, {@link RulesConfig#defaults()}. */
    public static RoundSnapshot decode(byte[] bytes) { return decode(bytes, RulesConfig.defaults()); }

    /**
     * Decodes a snapshot onto {@code base}: its rules are {@code base} at the saved difficulty. A test whose round runs
     * on variant rules passes the same variant here; production always uses {@link #decode(byte[])}.
     */
    public static RoundSnapshot decode(byte[] bytes, RulesConfig base) {
        java.util.Objects.requireNonNull(base, "base");
        if (bytes == null || bytes.length > MAX_BYTES + MAX_TROPHY_BYTES) throw new IllegalArgumentException("Invalid snapshot size");
        try {
            var in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != MAGIC) throw new IOException("Unsupported snapshot format");
            if (in.readInt() != SCHEMA) throw new IOException("Unsupported snapshot schema");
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
                UUID playerId = readUuid(in);
                String name = readText(in, 256);
                ParticipantRole role = ParticipantRole.valueOf(readText(in, 64));
                boolean online = in.readBoolean(), ready = in.readBoolean();
                long humanNanos = in.readLong(), joinedAt = in.readLong();
                int lifeSequence = in.readInt();
                int revivalCharges = in.readInt();
                MonsterRole monsterRole = MonsterRole.valueOf(readText(in, 64));
                long monsterCooldown = in.readLong();
                int deploymentSequence = in.readInt();
                var skillCooldowns = new LinkedHashMap<MonsterSkill, Long>();
                int skills = in.readInt();
                if (skills < 0 || skills > MonsterSkill.values().length) throw new IOException("Invalid skill cooldown count");
                for (int skillIndex = 0; skillIndex < skills; skillIndex++) {
                    var skill = MonsterSkill.fromId(readText(in, 128));
                    if (skillCooldowns.put(skill, in.readLong()) != null) throw new IOException("Duplicate skill cooldown");
                }
                MonsterWallet wallet = readWallet(in);
                long lifeHumanNanos = in.readLong();
                Participant p = new Participant(playerId, name, role, online, ready,
                        humanNanos, joinedAt, lifeSequence, revivalCharges,
                        monsterRole, monsterCooldown, deploymentSequence, skillCooldowns, wallet, lifeHumanNanos);
                if (players.put(playerId, p) != null) throw new IOException("Duplicate participant UUID");
            }
            RoundResult result = null;
            if (in.readBoolean()) {
                RoundResult.Kind kind = RoundResult.Kind.valueOf(readText(in, 64));
                UUID winner = in.readBoolean() ? readUuid(in) : null;
                result = new RoundResult(kind, winner, readText(in, 4096));
            }
            var looseTotems = new LinkedHashMap<UUID, LooseTotem>();
            int loose = in.readInt();
            if (loose < 0 || loose > LooseTotem.MAX_REGISTERED) throw new IOException("Invalid loose totem count");
            for (int i = 0; i < loose; i++) {
                UUID token = readUuid(in);
                UUID victim = readUuid(in);
                int victimLife = in.readInt();
                LooseTotem.Source source = LooseTotem.Source.valueOf(readText(in, 64));
                java.util.Optional<UUID> killer = in.readBoolean() ? java.util.Optional.of(readUuid(in)) : java.util.Optional.empty();
                long droppedAt = in.readLong();
                var place = new TotemPlace(readText(in, TotemPlace.MAX_DIMENSION_LENGTH * 4), in.readInt(), in.readInt(), in.readInt());
                var attended = in.readBoolean() ? java.util.OptionalLong.of(in.readLong()) : java.util.OptionalLong.empty();
                var totem = new LooseTotem(victim, victimLife, source, killer, droppedAt, place, attended);
                if (looseTotems.put(token, totem) != null) throw new IOException("Duplicate loose totem token");
            }
            int threats = in.readInt();
            if (threats < 0 || threats > players.size()) throw new IOException("Invalid threat count");
            var seen = new java.util.HashSet<UUID>();
            for (int i = 0; i < threats; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Threat for an unknown or repeated participant");
                players.put(playerId, p.withThreat(readThreat(in)));
            }
            int locked = in.readInt();
            if (locked < 0 || locked > players.size()) throw new IOException("Invalid hunt lock holder count");
            seen.clear();
            for (int i = 0; i < locked; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Hunt locks for an unknown or repeated participant");
                int lockCount = in.readInt();
                if (lockCount < 1 || lockCount > Participant.MAX_HUNT_LOCKS) throw new IOException("Invalid hunt lock count");
                var locks = new LinkedHashMap<UUID, Long>();
                for (int j = 0; j < lockCount; j++) {
                    if (locks.put(readUuid(in), in.readLong()) != null) throw new IOException("Duplicate hunt lock");
                }
                players.put(playerId, p.withHuntLocks(locks));
            }
            int witches = in.readInt();
            if (witches < 0 || witches > players.size()) throw new IOException("Invalid witch record count");
            seen.clear();
            for (int i = 0; i < witches; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Witch record for an unknown or repeated participant");
                players.put(playerId, p.withWitch(readWitch(in)));
            }
            int hunts = in.readInt();
            if (hunts < 0 || hunts > players.size()) throw new IOException("Invalid sortie count");
            seen.clear();
            for (int i = 0; i < hunts; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Sortie for an unknown or repeated participant");
                int tier = in.readInt();
                var quarry = in.readBoolean() ? java.util.Optional.of(readUuid(in)) : java.util.Optional.<UUID>empty();
                boolean landing = quarry.isPresent() && in.readBoolean();
                Sortie sortie;
                try { sortie = new Sortie(quarry, tier, landing); }
                catch (IllegalArgumentException invalid) { throw new IOException("Invalid sortie", invalid); }
                var restored = p.withSortie(sortie);
                if (!restored.sortie().equals(sortie)) throw new IOException("Sortie the participant cannot hold");
                players.put(playerId, restored);
            }
            boolean adminPaused = in.readBoolean();
            int waived = in.readInt();
            if (waived < 0 || waived > players.size()) throw new IOException("Invalid shelter waiver count");
            seen.clear();
            for (int i = 0; i < waived; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Shelter waiver for an unknown or repeated participant");
                players.put(playerId, p.waiveShelter());
            }
            int witchTotemStock = in.readInt();
            if (witchTotemStock < 0) throw new IOException("Invalid witch totem stock");
            var joinOrder = new java.util.ArrayList<UUID>();
            int entered = in.readInt();
            if (entered < 0 || entered > players.size()) throw new IOException("Invalid join order count");
            for (int i = 0; i < entered; i++) joinOrder.add(readUuid(in));
            int skinned = in.readInt();
            if (skinned < 0 || skinned > players.size()) throw new IOException("Invalid skin count");
            seen.clear();
            for (int i = 0; i < skinned; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Skin for an unknown or repeated participant");
                String value = readText(in, PlayerSkin.MAX_BYTES);
                String signature = in.readBoolean() ? readText(in, PlayerSkin.MAX_BYTES) : null;
                players.put(playerId, p.withSkinSeen(new PlayerSkin(value, signature)));
            }
            int hunters = in.readInt();
            if (hunters < 0 || hunters > players.size()) throw new IOException("Invalid monster kill tally count");
            seen.clear();
            for (int i = 0; i < hunters; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Monster kills for an unknown or repeated participant");
                var kills = new MonsterKills(in.readInt(), in.readLong());
                if (kills.equals(MonsterKills.NONE)) throw new IOException("Monster kill tally of a participant that killed none");
                players.put(playerId, p.withMonsterKills(kills));
            }
            int slayers = in.readInt();
            if (slayers < 0 || slayers > players.size()) throw new IOException("Invalid human kill score count");
            seen.clear();
            for (int i = 0; i < slayers; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Human kills for an unknown or repeated participant");
                int points = in.readInt();
                if (points <= 0) throw new IOException("Human kill score of a life that scored none");
                var t = p.threat();
                players.put(playerId, p.withThreat(new HumanThreat(t.lifeSequence(), t.monsterKills(), points, t.milestones())));
            }
            int bountyLocks = in.readInt();
            if (bountyLocks < 0 || bountyLocks > players.size()) throw new IOException("Invalid bounty lock count");
            seen.clear();
            for (int i = 0; i < bountyLocks; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Bounty lock for an unknown or repeated participant");
                int stars = in.readInt();
                if (stars == HumanThreat.UNLOCKED) throw new IOException("Bounty lock that locks nothing");
                var t = p.threat();
                try {
                    players.put(playerId, p.withThreat(new HumanThreat(t.lifeSequence(), t.monsterKills(), t.humanKillPoints(),
                            t.milestones(), stars)));
                } catch (IllegalArgumentException invalid) { throw new IOException("Invalid bounty lock", invalid); }
            }
            int finders = in.readInt();
            if (finders < 0 || finders > players.size()) throw new IOException("Invalid stronghold count");
            seen.clear();
            for (int i = 0; i < finders; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Stronghold for an unknown or repeated participant");
                players.put(playerId, p.withStronghold(new StrongholdPlace(in.readInt(), in.readInt(), in.readInt())));
            }
            int banked = in.readInt();
            if (banked < 0 || banked > players.size()) throw new IOException("Invalid banked spending count");
            seen.clear();
            for (int i = 0; i < banked; i++) {
                UUID playerId = readUuid(in);
                Participant p = players.get(playerId);
                if (p == null || !seen.add(playerId)) throw new IOException("Banked spending for an unknown or repeated participant");
                int spent = in.readInt();
                if (spent <= 0) throw new IOException("Banked spending of a player that banked none");
                players.put(playerId, p.withWitch(p.witch().withSpent(spent)));
            }
            var endPortals = readEndPortals(in, players);
            // The heads come last: the size limit bounds what precedes them, never the heads with it.
            if (bytes.length - in.available() > MAX_BYTES) throw new IOException("Snapshot exceeds size limit");
            if (in.available() > MAX_TROPHY_BYTES) throw new IOException("Too many trophies in snapshot");
            readTrophies(in, players);
            if (in.available() != 0) throw new IOException("Trailing snapshot data");
            if (remaining < 0) throw new IOException("Invalid remaining phase time");
            return new RoundSnapshot(id, sequence, seed, version, rules, phase, pause, challenge, remaining,
                    players, clean, uncertain, result, new RoundCommons(looseTotems, witchTotemStock, endPortals), adminPaused, joinOrder);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid round snapshot", invalid);
        }
    }

    private static void writeWallet(DataOutputStream out, MonsterWallet wallet) throws IOException {
        out.writeInt(wallet.coins()); out.writeBoolean(wallet.roleChosen());
        out.writeInt(wallet.nextGearSerial());
        for (var counts : java.util.List.of(wallet.bought(), wallet.order(), wallet.active())) {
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
        out.writeInt(wallet.netSpent());
        out.writeInt(wallet.parkedGear());
        out.writeByte(sneakSkillCode(wallet.sneakSkill()));
        writeCredits(out, wallet.sortieGather());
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

    /** The sneaking bow skill's stable stored code, independent of the enum's declaration order. */
    private static int sneakSkillCode(java.util.Optional<BowSkill> skill) {
        return skill.map(s -> switch (s) {
            case QUIVER -> 1; case BREATH -> 2;
            case GATHER -> throw new IllegalArgumentException("Gathering is not a sneaking skill");
        }).orElse(0);
    }

    private static java.util.Optional<BowSkill> sneakSkill(byte code) throws IOException {
        return switch (code) {
            case 0 -> java.util.Optional.empty();
            case 1 -> java.util.Optional.of(BowSkill.QUIVER);
            case 2 -> java.util.Optional.of(BowSkill.BREATH);
            default -> throw new IOException("Invalid sneaking bow skill");
        };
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
        for (int map = 0; map < 3; map++) {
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
        int netSpent = in.readInt();
        int parkedGear = in.readInt();
        var sneak = sneakSkill(in.readByte());
        var gathered = readCredits(in);
        return new MonsterWallet(coins, chosen, counts.get(0), counts.get(1), counts.get(2),
                gear.get(0), gear.get(1), serial, damage, parked, parkedGear, ticket, investment, netSpent, gathered, sneak);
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
