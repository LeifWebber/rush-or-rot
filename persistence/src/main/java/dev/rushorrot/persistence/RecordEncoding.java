package dev.rushorrot.persistence;

import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.core.record.ProgressWrite;
import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.ParticipantRole;
import java.io.*;
import java.util.*;

/** Deterministic, bounded encodings used by record rows and their integrity digests. */
final class RecordEncoding {
    private RecordEncoding() {}
    static byte[] progress(ProgressWrite value) {
        return encode(out -> {
            out.writeUTF("HR_PROGRESS_1"); uuid(out, value.roundId()); uuid(out, value.eventId()); uuid(out, value.playerId());
            out.writeUTF(value.playerName()); strings(out, value.completedAdvancementIds());
            out.writeUTF(value.advancementSetFingerprint()); out.writeBoolean(value.enteredEnd()); out.writeLong(value.challengeNanos());
        });
    }
    static ProgressWrite progress(byte[] payload) {
        return decode(payload, in -> {
            if (!in.readUTF().equals("HR_PROGRESS_1")) throw new IOException("Invalid progress format");
            return new ProgressWrite(uuid(in), uuid(in), uuid(in), in.readUTF(), strings(in), in.readUTF(), in.readBoolean(), in.readLong());
        });
    }
    static byte[] participant(ParticipantRecord value) {
        return encode(out -> {
            out.writeUTF("HR_PARTICIPANT_2"); uuid(out, value.playerId()); out.writeUTF(value.playerName());
            out.writeLong(value.joinedAtChallengeNanos()); out.writeLong(value.humanNanos());
            out.writeInt(value.deathCount()); out.writeInt(value.revivalCount()); out.writeInt(value.advancementCount());
            optionalLong(out, value.firstEndNanos());
            out.writeUTF(value.finalRole().name()); strings(out, value.advancementSetFingerprints());
            // The skin, monster kills, latest revival and first-dragon damage.
            out.writeBoolean(value.skin() != null);
            if (value.skin() != null) {
                out.writeUTF(value.skin().value());
                out.writeBoolean(value.skin().signature() != null);
                if (value.skin().signature() != null) out.writeUTF(value.skin().signature());
            }
            out.writeInt(value.monsterKills()); optionalLong(out, value.lastMonsterKillNanos());
            optionalLong(out, value.lastRevivalNanos());
            out.writeDouble(value.firstDragonDamage()); optionalLong(out, value.lastDragonDamageSequence());
        });
    }
    static ParticipantRecord participant(byte[] payload) {
        return decode(payload, in -> {
            if (!in.readUTF().equals("HR_PARTICIPANT_2")) throw new IOException("Invalid participant format");
            UUID player = uuid(in); String name = in.readUTF(); long joined = in.readLong(), human = in.readLong();
            int deaths = in.readInt(), revivals = in.readInt(), advancements = in.readInt();
            Long firstEnd = optionalLong(in); var role = ParticipantRole.valueOf(in.readUTF()); var fingerprints = strings(in);
            PlayerSkin skin = null;
            if (in.readBoolean()) {
                String value = in.readUTF();
                skin = new PlayerSkin(value, in.readBoolean() ? in.readUTF() : null);
            }
            int kills = in.readInt(); Long lastKill = optionalLong(in), lastRevival = optionalLong(in);
            double damage = in.readDouble(); Long lastHit = optionalLong(in);
            return new ParticipantRecord(player, name, joined, human, deaths, revivals, advancements, firstEnd, role, fingerprints,
                    skin, kills, lastKill, lastRevival, damage, lastHit);
        });
    }
    record Finisher(UUID roundId, FinisherLook look) {}
    static byte[] finisher(UUID round, FinisherLook value) {
        return encode(out -> {
            out.writeUTF("HR_FINISHER_1"); uuid(out, round); uuid(out, value.playerId());
            for (String item : value.equipment()) optionalText(out, item);
            optionalText(out, value.killItem());
        });
    }
    static Finisher finisher(byte[] payload) {
        return decode(payload, in -> {
            if (!in.readUTF().equals("HR_FINISHER_1")) throw new IOException("Invalid finisher format");
            UUID round = uuid(in), player = uuid(in);
            var equipment = new ArrayList<String>();
            for (int slot = 0; slot < FinisherLook.SLOTS; slot++) equipment.add(optionalText(in));
            return new Finisher(round, new FinisherLook(player, equipment, optionalText(in)));
        });
    }
    private static void optionalLong(DataOutputStream out, Long value) throws IOException {
        out.writeBoolean(value != null); if (value != null) out.writeLong(value);
    }
    private static Long optionalLong(DataInputStream in) throws IOException { return in.readBoolean() ? in.readLong() : null; }
    private static void optionalText(DataOutputStream out, String value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) {
            byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            out.writeInt(bytes.length); out.write(bytes);
        }
    }
    private static String optionalText(DataInputStream in) throws IOException {
        if (!in.readBoolean()) return null;
        int length = in.readInt();
        if (length < 1 || length > FinisherLook.MAX_ITEM_BYTES || length > in.available()) throw new IOException("Invalid item text length");
        return java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(in.readNBytes(length))).toString();
    }
    /**
     * A settled round as the records keep it ({@link RoundRecord}). Its own format, apart from the round snapshot's, so a
     * change of the snapshot format never touches the records; changing this one is a records migration.
     */
    static byte[] roundRecord(RoundRecord value) {
        return encode(out -> {
            out.writeUTF("HR_ROUND_RECORD_1"); uuid(out, value.roundId()); out.writeLong(value.sequence()); out.writeLong(value.seed());
            out.writeUTF(value.difficulty().name()); out.writeUTF(value.result().kind().name());
            out.writeBoolean(value.result().winner() != null); if (value.result().winner() != null) uuid(out, value.result().winner());
            out.writeUTF(value.result().reason()); out.writeLong(value.challengeNanos()); out.writeBoolean(value.timingUncertain());
        });
    }
    static RoundRecord roundRecord(byte[] payload) {
        return decode(payload, in -> {
            if (!in.readUTF().equals("HR_ROUND_RECORD_1")) throw new IOException("Invalid round record format");
            UUID round = uuid(in); long sequence = in.readLong(), seed = in.readLong();
            var difficulty = Difficulty.valueOf(in.readUTF()); var kind = RoundResult.Kind.valueOf(in.readUTF());
            UUID winner = in.readBoolean() ? uuid(in) : null;
            var result = new RoundResult(kind, winner, in.readUTF());
            return new RoundRecord(round, sequence, seed, difficulty, result, in.readLong(), in.readBoolean());
        });
    }
    /*
     * The digests of a history projection. They take the stored payload as opaque bytes: records schema 11 digests round
     * records ({@link #roundRecord}), schema 10 digested round snapshots, and its migration checks the old chain with the
     * very same functions before it writes the new one.
     */
    static byte[] historyDigest(byte[] payload, boolean trusted) {
        return WriteDigest.payload(encode(out -> { out.writeUTF("HR_HISTORY_1"); out.writeBoolean(trusted); out.write(payload); }));
    }
    static byte[] historyDigest(byte[] payload, boolean trusted, long edition) {
        if (edition == 1) return historyDigest(payload, trusted);
        return WriteDigest.payload(encode(out -> {
            out.writeUTF("HR_HISTORY_2"); out.writeLong(edition); out.writeBoolean(trusted); out.write(payload);
        }));
    }
    /** A voided projection digests apart from the one it set aside; one that is not voided digests by its edition alone. */
    static byte[] historyDigest(byte[] payload, boolean trusted, long edition, boolean voided) {
        if (!voided) return historyDigest(payload, trusted, edition);
        if (edition < 2) throw new IllegalArgumentException("Only a revision voids a history");
        return WriteDigest.payload(encode(out -> {
            out.writeUTF("HR_HISTORY_VOID_1"); out.writeLong(edition); out.writeBoolean(trusted); out.write(payload);
        }));
    }
    /**
     * A history's immutable original: its round record, the trust in its winner and whether the round settled through
     * first-dragon evidence. The revision chain still starts from {@link #historyDigest(byte[], boolean)} of the same bytes.
     */
    static byte[] originalDigest(byte[] payload, boolean trusted, boolean firstDragonEvidence) {
        return WriteDigest.payload(encode(out -> {
            out.writeUTF("HR_HISTORY_ORIGINAL_1"); out.writeBoolean(trusted); out.writeBoolean(firstDragonEvidence); out.write(payload);
        }));
    }
    /** A request to start a season at {@code firstSequence}, the owning write of its audit. */
    static byte[] season(long firstSequence, UUID operationId) {
        return encode(out -> { out.writeUTF("HR_SEASON_1"); out.writeLong(firstSequence); uuid(out, operationId); });
    }
    static byte[] edition(dev.rushorrot.core.record.SeasonEdition value) {
        return encode(out -> {
            out.writeUTF("HR_SEASON_EDITION_1"); out.writeInt(value.season()); out.writeUTF(value.modVersion());
            out.writeUTF(value.rulesVersion()); out.writeBoolean(value.automatic());
        });
    }
    static byte[] audit(AdminAudit value) {
        return encode(out -> {
            out.writeUTF("HR_ADMIN_AUDIT_1"); uuid(out, value.operationId());
            out.writeBoolean(value.roundId() != null); if (value.roundId() != null) uuid(out, value.roundId());
            out.writeUTF(value.actor()); out.writeUTF(value.action()); out.writeUTF(value.reason());
            out.writeUTF(value.beforeValue()); out.writeUTF(value.afterValue()); out.writeLong(value.occurredAtEpochMillis());
        });
    }
    static byte[] revision(HistoryRevision value) {
        return encode(out -> {
            out.writeUTF("HR_HISTORY_REVISION_1"); uuid(out, value.operationId()); uuid(out, value.roundId());
            out.writeLong(value.expectedEdition()); out.writeUTF(value.result().kind().name());
            out.writeBoolean(value.result().winner() != null); if (value.result().winner() != null) uuid(out, value.result().winner());
            out.writeUTF(value.result().reason()); out.writeLong(value.challengeNanos());
            out.writeBoolean(value.timingUncertain()); out.writeUTF(value.action().name());
        });
    }
    static HistoryRevision revision(byte[] payload) {
        return decode(payload, in -> {
            if (!in.readUTF().equals("HR_HISTORY_REVISION_1")) throw new IOException("Invalid revision format");
            UUID operationId = uuid(in), roundId = uuid(in); long expected = in.readLong();
            var kind = RoundResult.Kind.valueOf(in.readUTF()); UUID winner = in.readBoolean() ? uuid(in) : null;
            var result = new RoundResult(kind, winner, in.readUTF());
            return new HistoryRevision(operationId, roundId, expected, result, in.readLong(), in.readBoolean(), HistoryRevision.Action.valueOf(in.readUTF()));
        });
    }
    static byte[] participantDigest(UUID round, int lifeSequence, byte[] payload) {
        return WriteDigest.payload(encode(out -> { uuid(out, round); out.writeInt(lifeSequence); out.write(payload); }));
    }
    /** An automatic report claim: one per player, round and edition. */
    static byte[] claimDigest(UUID playerId, UUID roundId, int edition, boolean delivered) {
        return WriteDigest.payload(encode(out -> {
            out.writeUTF("HR_CLAIM_2"); uuid(out, playerId); uuid(out, roundId); out.writeInt(edition); out.writeBoolean(delivered);
        }));
    }
    private static void uuid(DataOutputStream out, UUID value) throws IOException {
        out.writeLong(value.getMostSignificantBits()); out.writeLong(value.getLeastSignificantBits());
    }
    private static UUID uuid(DataInputStream in) throws IOException { return new UUID(in.readLong(), in.readLong()); }
    private static void strings(DataOutputStream out, Set<String> values) throws IOException {
        out.writeInt(values.size()); for (String value : new TreeSet<>(values)) out.writeUTF(value);
    }
    private static Set<String> strings(DataInputStream in) throws IOException {
        int count = in.readInt(); if (count < 0 || count > 10_000) throw new IOException("Unbounded set");
        var result = new LinkedHashSet<String>();
        for (int index = 0; index < count; index++) if (!result.add(in.readUTF())) throw new IOException("Duplicate set value");
        return result;
    }
    private static byte[] encode(Encoder encoder) {
        try {
            var bytes = new ByteArrayOutputStream(); try (var out = new DataOutputStream(bytes)) { encoder.write(out); }
            if (bytes.size() > 8 * 1024 * 1024) throw new IllegalArgumentException("Record too large");
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
    }
    private static <T> T decode(byte[] bytes, Decoder<T> decoder) {
        if (bytes == null || bytes.length > 8 * 1024 * 1024) throw new IllegalArgumentException("Invalid record size");
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            T value = decoder.read(in); if (in.available() != 0) throw new IOException("Trailing record bytes"); return value;
        } catch (IOException | IllegalArgumentException invalid) { throw new IllegalArgumentException("Invalid record payload", invalid); }
    }
    @FunctionalInterface private interface Encoder { void write(DataOutputStream out) throws IOException; }
    @FunctionalInterface private interface Decoder<T> { T read(DataInputStream in) throws IOException; }
}
