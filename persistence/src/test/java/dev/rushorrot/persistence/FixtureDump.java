package dev.rushorrot.persistence;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.RoundHistory;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Everything the records show through the store's public reads, rendered as deterministic text: sets and maps sorted,
 * rules as their difficulty (all a settled round keeps of them). Two builds that render the same text for one database
 * show their players the same records, which is how a records migration is checked against what the older build showed.
 */
final class FixtureDump {
    private FixtureDump() {}

    /** Every season's pages and every settled round's details, for {@code players} and round sequences 1..{@code lastSequence}. */
    static String of(SqliteRoundStore store, List<UUID> players, long lastSequence) throws Exception {
        var out = new StringBuilder();
        line(out, "seasons", store.seasons());
        line(out, "currentSeason", store.currentSeason());
        line(out, "audits", store.audits(null, 1000, 0));
        var rounds = new ArrayList<RoundHistory>();
        for (var season : store.seasons()) {
            int s = season.number();
            String at = "season " + s + " ";
            var histories = store.history(s, 1000, 0);
            rounds.addAll(histories);
            line(out, at + "history", histories);
            line(out, at + "leaderboard", store.leaderboard(s, 1000, 0));
            line(out, at + "leaderboardSize", store.leaderboardSize(s));
            line(out, at + "champion", store.champion(s));
            line(out, at + "honourRoll", store.honourRoll(s));
            line(out, at + "roundListings", store.roundListings(s, 1000, 0));
            line(out, at + "latestArchiveRound", store.latestArchiveRound(s));
            for (UUID player : players) line(out, at + "career " + player, store.career(s, player));
            for (long sequence = 1; sequence <= lastSequence; sequence++) {
                line(out, at + "archiveRoundAt " + sequence, store.archiveRoundAt(s, sequence));
            }
        }
        for (long sequence = 1; sequence <= lastSequence; sequence++) {
            line(out, "historyBySequence " + sequence, store.historyBySequence(sequence));
            line(out, "recordBefore " + sequence, store.recordBefore(sequence));
            line(out, "seasonOf " + sequence, store.seasonOf(sequence));
        }
        for (UUID player : players) line(out, "latestAutomaticBookClaim " + player, store.latestAutomaticBookClaim(player));
        for (var round : rounds) {
            UUID id = round.roundId();
            String at = "round " + round.sequence() + " ";
            line(out, at + "roundHistory", store.roundHistory(id));
            line(out, at + "roundCard", store.roundCard(id));
            line(out, at + "historyRevisions", store.historyRevisions(id, 1000, 0));
            line(out, at + "audits", store.audits(id, 1000, 0));
            line(out, at + "participants", store.participantRecords(id, 1000, 0));
            line(out, at + "participantCount", store.participantCount(id));
            line(out, at + "endEntrantCount", store.endEntrantCount(id));
            line(out, at + "finisherLook", store.finisherLook(id));
            line(out, at + "recordBreak", store.recordBreak(id));
            for (UUID player : players) {
                line(out, at + "advancementIds " + player, store.advancementIds(id, player, 1000, 0));
                line(out, at + "crownCeremonyPlayed " + player, store.crownCeremonyPlayed(id, player));
                line(out, at + "reportFacts " + player, store.reportFacts(id, player));
            }
        }
        return out.toString();
    }

    private static void line(StringBuilder out, String label, Object value) {
        out.append(label).append(" = ").append(render(value)).append('\n');
    }

    static String render(Object value) {
        if (value == null) return "null";
        if (value instanceof RulesConfig rules) return "rules(" + rules.difficulty() + ")";
        if (value instanceof Optional<?> optional) return optional.map(inner -> "some(" + render(inner) + ")").orElse("none");
        if (value instanceof OptionalLong optional) return optional.isPresent() ? "some(" + optional.getAsLong() + ")" : "none";
        if (value instanceof OptionalInt optional) return optional.isPresent() ? "some(" + optional.getAsInt() + ")" : "none";
        if (value instanceof List<?> list) return list.stream().map(FixtureDump::render).collect(Collectors.joining(", ", "[", "]"));
        if (value instanceof Collection<?> set) return set.stream().map(FixtureDump::render).sorted().collect(Collectors.joining(", ", "{", "}"));
        if (value instanceof Map<?, ?> map) {
            var sorted = new TreeMap<String, String>();
            map.forEach((key, item) -> sorted.put(render(key), render(item)));
            return sorted.entrySet().stream().map(entry -> entry.getKey() + ":" + entry.getValue()).collect(Collectors.joining(", ", "{", "}"));
        }
        if (value instanceof Record record) {
            var parts = new ArrayList<String>();
            for (RecordComponent component : record.getClass().getRecordComponents()) {
                try { parts.add(component.getName() + "=" + render(component.getAccessor().invoke(record))); }
                catch (ReflectiveOperationException impossible) { throw new IllegalStateException(impossible); }
            }
            return record.getClass().getSimpleName() + "(" + String.join(", ", parts) + ")";
        }
        return String.valueOf(value);
    }
}
