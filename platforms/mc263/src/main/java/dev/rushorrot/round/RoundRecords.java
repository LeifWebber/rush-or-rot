package dev.rushorrot.round;

import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.Career;
import dev.rushorrot.core.record.Champion;
import dev.rushorrot.core.record.LeaderboardEntry;
import dev.rushorrot.core.record.ParticipantRecord;
import dev.rushorrot.core.record.RoundCard;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.record.RoundListing;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * The record queries of a {@link RoundSession}: history, boards, honours, careers, seasons, rosters and audits, plus the
 * crown-ceremony bookkeeping the camp reads alongside them.
 *
 * <p>Threading follows the session's: every method is called on the server main thread, where it reads the sequence
 * of the round in play, and the store is touched only on the session's IO thread. Each future is gated, bounded and
 * completed on the server callback executor by the session's {@link Reads}.
 */
public final class RoundRecords {
    /** One unit of IO-thread work against the session's store. */
    @FunctionalInterface
    interface StoreRead<T> { T read(SqliteRoundStore store) throws Exception; }

    /** The session's query gate: runs {@code read} on the IO thread and completes the future on the callback executor. */
    @FunctionalInterface
    interface Reads { <T> CompletableFuture<T> query(StoreRead<T> read); }

    private final Reads reads;
    private final LongSupplier playingSequence;

    /**
     * @param playingSequence read on the main thread: the sequence of the round in play; with none, a sequence every
     *     season starts before, so the latest season
     */
    RoundRecords(Reads reads, LongSupplier playingSequence) {
        this.reads = Objects.requireNonNull(reads);
        this.playingSequence = Objects.requireNonNull(playingSequence);
    }

    private <T> CompletableFuture<T> query(StoreRead<T> read) { return reads.query(read); }

    /*
     * Record queries count one season. Without a season they count the season in play: the one the current round
     * belongs to. A season started while a round is under way takes effect with the next round (its first sequence),
     * so until then the boards, titles and careers stay those of the season the round began in.
     */

    /** A page of the season in play's settled rounds, newest first, voided ones included. */
    public CompletableFuture<List<RoundHistory>> history(int limit, int offset) {
        long playing = playingSequence.getAsLong();
        return query(store -> store.history(seasonInPlay(store, playing), limit, offset));
    }
    /** A page of {@code season}'s settled rounds, newest first, voided ones included. */
    public CompletableFuture<List<RoundHistory>> history(int season, int limit, int offset) {
        return query(store -> store.history(season, limit, offset));
    }
    public CompletableFuture<Optional<RoundHistory>> history(UUID roundId) {
        return query(store -> store.roundHistory(roundId));
    }
    public CompletableFuture<Optional<RoundHistory>> historyBySequence(long sequence) {
        return query(store -> store.historyBySequence(sequence));
    }
    public CompletableFuture<Optional<RoundHistory>> latestHistoryBefore(long sequence) {
        return query(store -> store.latestHistoryBefore(sequence));
    }
    /** Everything {@code roundId}'s report shows {@code reader}, as one query; empty while the round is not settled. */
    public CompletableFuture<Optional<dev.rushorrot.core.book.ReportFacts>> report(UUID roundId, UUID reader) {
        return query(store -> store.reportFacts(roundId, reader));
    }
    /** A page of the season in play's fastest-clear board. */
    public CompletableFuture<List<LeaderboardEntry>> leaderboard(int limit, int offset) {
        long playing = playingSequence.getAsLong();
        return query(store -> store.leaderboard(seasonInPlay(store, playing), limit, offset));
    }
    /** A page of {@code season}'s fastest-clear board, as it stands (a past season's is final). */
    public CompletableFuture<List<LeaderboardEntry>> leaderboard(int season, int limit, int offset) {
        return query(store -> store.leaderboard(season, limit, offset));
    }
    /** The reigning champion with the head of the fastest-clear board, read together as one query. */
    public record Honours(Optional<Champion> champion, List<LeaderboardEntry> fastest) {
        public Honours { Objects.requireNonNull(champion); fastest = List.copyOf(fastest); }
    }
    public CompletableFuture<Honours> honours(int fastest) {
        long playing = playingSequence.getAsLong();
        return query(store -> {
            int season = seasonInPlay(store, playing);
            return new Honours(store.champion(season), store.leaderboard(season, fastest, 0));
        });
    }
    /** The season in play's reigning champion with the look they won in, read together for the camp's podium. */
    public CompletableFuture<Optional<dev.rushorrot.core.record.ChampionStand>> championStand() {
        long playing = playingSequence.getAsLong();
        return query(store -> {
            var champion = store.champion(seasonInPlay(store, playing));
            if (champion.isEmpty()) return Optional.<dev.rushorrot.core.record.ChampionStand>empty();
            var crowned = champion.orElseThrow();
            return Optional.of(new dev.rushorrot.core.record.ChampionStand(crowned, store.finisherLook(crowned.round().roundId())));
        });
    }
    /** The season in play's winners, reigning champion and fastest-clear record holders, read together as one query. */
    public CompletableFuture<dev.rushorrot.core.record.HonourRoll> honourRoll() {
        long playing = playingSequence.getAsLong();
        return query(store -> store.honourRoll(seasonInPlay(store, playing)));
    }
    /**
     * What a settled round's clear did to its season's and its winner's records, against the earlier rounds of its own
     * season; NONE before it settles, and for a voided round.
     */
    public CompletableFuture<dev.rushorrot.core.record.RecordBreak> recordBreak(UUID roundId) {
        return query(store -> store.recordBreak(roundId));
    }
    /** Whether the camp has played {@code player}'s crown ceremony for {@code roundId}. */
    public CompletableFuture<Boolean> crownCeremonyPlayed(UUID roundId, UUID player) {
        return query(store -> store.crownCeremonyPlayed(roundId, player));
    }
    /**
     * Records the crown ceremony just played. Not durable evidence: a lost write only means the ceremony plays once more
     * after a restart, so a failure never stops the session.
     */
    public CompletableFuture<Boolean> recordCrownCeremony(UUID roundId, UUID player) {
        return query(store -> store.recordCrownCeremony(roundId, player));
    }
    /** The season in play's settled rounds, newest first, each with its established winner's record. */
    public CompletableFuture<List<RoundListing>> roundListings(int limit, int offset) {
        long playing = playingSequence.getAsLong();
        return query(store -> store.roundListings(seasonInPlay(store, playing), limit, offset));
    }
    /** {@code season}'s settled rounds, newest first, each with its established winner's record. */
    public CompletableFuture<List<RoundListing>> roundListings(int season, int limit, int offset) {
        return query(store -> store.roundListings(season, limit, offset));
    }
    public CompletableFuture<Optional<RoundCard>> roundCard(UUID roundId) {
        return query(store -> store.roundCard(roundId));
    }
    /** One player's record over the season in play; empty when they have not taken part in it. */
    public CompletableFuture<Optional<Career>> career(UUID playerId) {
        long playing = playingSequence.getAsLong();
        return query(store -> store.career(seasonInPlay(store, playing), playerId));
    }
    /**
     * One player's record over the season in play, with that season's name when there has been more than one season
     * (empty while there has only been the first, which needs no name).
     */
    public record SeasonCareer(Optional<String> season, Optional<Career> career) {
        public SeasonCareer { Objects.requireNonNull(season); Objects.requireNonNull(career); }
    }
    public CompletableFuture<SeasonCareer> seasonCareer(UUID playerId) {
        long playing = playingSequence.getAsLong();
        return query(store -> {
            var seasons = store.seasons();
            var season = dev.rushorrot.core.record.Season.of(seasons, playing);
            return new SeasonCareer(seasons.size() > 1 ? Optional.of(season.title()) : Optional.empty(),
                    store.career(season.number(), playerId));
        });
    }
    /** One player's record over {@code season}; empty when they did not take part in it. */
    public CompletableFuture<Optional<Career>> career(int season, UUID playerId) {
        return query(store -> store.career(season, playerId));
    }
    /** Every season by number, the first included. */
    public CompletableFuture<List<dev.rushorrot.core.record.Season>> seasons() {
        return query(SqliteRoundStore::seasons);
    }
    /**
     * The latest season started. While a round that began before it is still under way, this is already the new season,
     * though the season in play (which the record queries count by default) is still the round's own; see
     * {@link #seasonInPlay()}.
     */
    public CompletableFuture<dev.rushorrot.core.record.Season> currentSeason() {
        return query(SqliteRoundStore::currentSeason);
    }
    /** The season the current round belongs to: the one the record queries count when not given a season. */
    public CompletableFuture<dev.rushorrot.core.record.Season> seasonInPlay() {
        long playing = playingSequence.getAsLong();
        return query(store -> store.seasonOf(playing));
    }
    /** The seasons before the season in play, latest first: the ones that have ended. */
    public CompletableFuture<List<dev.rushorrot.core.record.Season>> pastSeasons() {
        long playing = playingSequence.getAsLong();
        return query(store -> {
            int now = seasonInPlay(store, playing);
            return store.seasons().stream().filter(season -> season.number() < now).toList().reversed();
        });
    }
    /** Every recorded season edition (the build each season started under), by season number. */
    public CompletableFuture<java.util.Map<Integer, dev.rushorrot.core.record.SeasonEdition>> seasonEditions() {
        return query(store -> store.seasonEditions().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                dev.rushorrot.core.record.SeasonEdition::season, edition -> edition)));
    }
    /**
     * The edition of the latest season when its opening notice is due to {@code player}
     * ({@link dev.rushorrot.core.record.SeasonNotice}) and they have not been told yet; empty otherwise. Only reads: the
     * caller tells the player, then {@link #markSeasonNoticeSeen}.
     */
    public CompletableFuture<Optional<dev.rushorrot.core.record.SeasonEdition>> seasonNoticeDue(UUID player) {
        Objects.requireNonNull(player);
        return query(store -> {
            var latest = store.currentSeason();
            var edition = dev.rushorrot.core.record.SeasonNotice.due(latest, store.seasonEditions());
            return edition.isEmpty() || store.noticeSeen(latest.number(), player) ? Optional.empty() : edition;
        });
    }
    /**
     * Records that {@code player} has been told season {@code season} opened; false when that was already recorded. Not
     * durable evidence: a failure never stops the session, and only means the player may be told again on a later join.
     */
    public CompletableFuture<Boolean> markSeasonNoticeSeen(int season, UUID player) {
        Objects.requireNonNull(player);
        return query(store -> store.markNoticeSeen(season, player));
    }
    /** On the IO thread: the number of the season {@code playing} belongs to. */
    private static int seasonInPlay(SqliteRoundStore store, long playing) throws java.sql.SQLException {
        return store.seasonOf(playing).number();
    }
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
        long sequence = seek.sequence(), playing = playingSequence.getAsLong();
        return query(store -> {
            int season = seasonInPlay(store, playing);
            return switch (seek.kind()) {
                case LATEST -> store.latestArchiveRound(season);
                case AT -> store.archiveRoundAt(season, sequence);
                case BEFORE -> store.archiveRoundBefore(season, sequence);
                case AFTER -> store.archiveRoundAfter(season, sequence);
            };
        });
    }
    public CompletableFuture<Optional<Roster>> roster(UUID roundId, int limit, int offset) {
        return query(store -> {
            var round = store.roundHistory(roundId);
            return round.isEmpty() ? Optional.<Roster>empty()
                    : Optional.of(new Roster(round.get(), store.participantRecords(roundId, limit, offset)));
        });
    }
    public CompletableFuture<List<ParticipantRecord>> participants(UUID roundId, int limit, int offset) {
        return query(store -> store.participantRecords(roundId, limit, offset));
    }
    public CompletableFuture<Optional<ParticipantRecord>> participant(UUID roundId, UUID playerId) {
        return query(store -> store.participantRecord(roundId, playerId));
    }
    public CompletableFuture<Long> participantCount(UUID roundId) { return query(store -> store.participantCount(roundId)); }
    public CompletableFuture<List<AdminAudit>> audits(UUID roundId, int limit, int offset) {
        return query(store -> store.audits(roundId, limit, offset));
    }
}
