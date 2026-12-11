package dev.rushorrot.core.book;

import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.api.OperationResult;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.record.BookClaim;
import dev.rushorrot.core.record.RoundHistory;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Hands out round reports. Each player is owed one automatic copy of the newest settled round's report (per edition),
 * kept in a durable ledger; the record desk hands out further copies of any round on request, rate limited and never
 * touching that ledger. Async IO is supplied by the owner; the delivery adapter rechecks active scope on the game thread.
 */
public final class HistoryBookService {
    public static final long MANUAL_COOLDOWN_NANOS = 5_000_000_000L;
    private static final int MAX_TRACKED_PLAYERS = 4_096;

    public interface HistorySource {
        CompletionStage<Optional<RoundHistory>> latestHistoryBefore(long sequence);
        /** Everything {@code roundId}'s report shows {@code reader}, in one read; empty while the round is not settled. */
        CompletionStage<Optional<ReportFacts>> report(UUID roundId, UUID reader);
    }

    /** The ledger of automatic copies only; manual copies are never recorded in it. */
    public interface Claims {
        /**
         * Existing delivered claims must never be reset by this operation. Empty when a revision has made
         * {@code edition} stale since it was read: the next attempt claims the new edition.
         */
        CompletionStage<Optional<BookClaim>> ensureAutomaticBookClaim(UUID playerId, UUID roundId, int edition);
        /** True also covers an already acknowledged delivery; false means the key was not acknowledged. */
        CompletionStage<Boolean> markBookDelivered(BookClaim claim);
    }

    public enum Status { DELIVERED, ALREADY_DELIVERED, INVENTORY_FULL, OFFLINE, NO_HISTORY,
        RATE_LIMITED, BUSY, STALE_SCOPE, RETRYABLE_FAILURE }

    public record Result(Status status, Optional<BookPort.Book> book) {
        public Result { Objects.requireNonNull(status); Objects.requireNonNull(book); }
        public static Result of(Status status) { return new Result(status, Optional.empty()); }
    }

    private final HistorySource source;
    private final Claims claims;
    private final BookPort delivery;
    private final MonotonicClock clock;
    private final Set<UUID> inFlight = new HashSet<>();
    private final Map<UUID, Long> manualTimes = new HashMap<>();
    /**
     * A desk copy whose inventory save was not confirmed stays where it was put; claiming that round again reuses its
     * operation, so the port finds that copy and saves it again instead of adding another.
     */
    private record UnsavedManual(UUID roundId, UUID operationId) {}
    private final Map<UUID, UnsavedManual> unsavedManual = new HashMap<>();

    public HistoryBookService(HistorySource source, Claims claims, BookPort delivery, MonotonicClock clock) {
        this.source = Objects.requireNonNull(source); this.claims = Objects.requireNonNull(claims);
        this.delivery = Objects.requireNonNull(delivery); this.clock = Objects.requireNonNull(clock);
    }

    /**
     * The automatic copy of the newest round settled before {@code beforeSequence}. Its operation ID is derived from the
     * ledger key, so a delivery whose inventory save or acknowledgement failed is retried as the very same operation.
     */
    public CompletionStage<Result> automatic(UUID playerId, long beforeSequence, OperationTag scope) {
        Objects.requireNonNull(playerId); Objects.requireNonNull(scope);
        if (beforeSequence < 1) throw new IllegalArgumentException("Invalid current round sequence");
        return start(playerId, false, () -> source.latestHistoryBefore(beforeSequence).thenCompose(history -> {
            if (history.isEmpty()) return completed(Status.NO_HISTORY);
            RoundHistory round = history.orElseThrow();
            if (round.sequence() >= beforeSequence) return completed(Status.STALE_SCOPE);
            int edition = Math.toIntExact(round.edition());
            return claims.ensureAutomaticBookClaim(playerId, round.roundId(), edition).thenCompose(claimed -> {
                if (claimed.isEmpty()) return completed(Status.RETRYABLE_FAILURE);
                var claim = claimed.get();
                if (!claim.playerId().equals(playerId) || !claim.roundId().equals(round.roundId())
                        || claim.edition() != edition) return completed(Status.RETRYABLE_FAILURE);
                if (claim.delivered()) return completed(Status.ALREADY_DELIVERED);
                var tag = new OperationTag(scope.roundId(), automaticOperationId(claim), scope.stateVersion());
                return source.report(round.roundId(), playerId).thenCompose(facts -> {
                    // A revision between the two reads: the next attempt claims the new edition.
                    if (facts.isEmpty() || facts.get().round().edition() != edition) return completed(Status.RETRYABLE_FAILURE);
                    var book = HistoryBookComposer.compose(facts.get());
                    return delivery.deliver(tag, playerId, book, BookPort.Copy.AUTOMATIC).thenCompose(result -> {
                        Result outcome = interpret(tag, book, result);
                        if (outcome.status() != Status.DELIVERED) return CompletableFuture.completedFuture(outcome);
                        // The adapter has saved inventory before this durable acknowledgement is attempted.
                        return claims.markBookDelivered(claim).thenApply(acknowledged -> acknowledged
                                ? outcome : Result.of(Status.RETRYABLE_FAILURE));
                    });
                });
            });
        }));
    }

    /**
     * A copy of {@code sourceRound}'s report claimed at the record desk (or by command): rate limited, never consuming or
     * creating an automatic claim, and never replacing another book. Each claim is a fresh operation, except right after
     * one whose save was not confirmed: claiming the same round again retries that copy rather than adding a second.
     */
    public CompletionStage<Result> manual(UUID playerId, UUID sourceRound, OperationTag scope) {
        Objects.requireNonNull(playerId); Objects.requireNonNull(sourceRound); Objects.requireNonNull(scope);
        return start(playerId, true, () -> source.report(sourceRound, playerId).thenCompose(facts -> {
            if (facts.isEmpty()) return completed(Status.NO_HISTORY);
            if (!facts.get().round().roundId().equals(sourceRound)) return completed(Status.STALE_SCOPE);
            UUID operation;
            synchronized (this) {
                var unsaved = unsavedManual.get(playerId);
                operation = unsaved != null && unsaved.roundId().equals(sourceRound) ? unsaved.operationId() : UUID.randomUUID();
            }
            var tag = new OperationTag(scope.roundId(), operation, scope.stateVersion());
            var book = HistoryBookComposer.compose(facts.get());
            return delivery.deliver(tag, playerId, book, BookPort.Copy.MANUAL).thenApply(result -> {
                var outcome = interpret(tag, book, result);
                synchronized (this) {
                    if (outcome.status() == Status.RETRYABLE_FAILURE && unsavedManual.size() < MAX_TRACKED_PLAYERS)
                        unsavedManual.put(playerId, new UnsavedManual(sourceRound, operation));
                    else unsavedManual.remove(playerId);
                }
                return outcome;
            });
        }));
    }

    /**
     * The deterministic operation of a claim's automatic delivery. The trailing {@code /1} is the volume the builds before
     * reports derived it from (the automatic copy was always volume 1): keeping it lets a schema-6 book that reached an
     * inventory but was never acknowledged be found again by its operation when the migrated claim is retried.
     */
    public static UUID automaticOperationId(BookClaim claim) {
        return UUID.nameUUIDFromBytes(("ror-auto-book/" + claim.playerId() + "/" + claim.roundId()
                + "/" + claim.edition() + "/1").getBytes(StandardCharsets.UTF_8));
    }

    private CompletionStage<Result> start(UUID playerId, boolean manual, Supplier<CompletionStage<Result>> request) {
        synchronized (this) {
            if (inFlight.contains(playerId) || inFlight.size() >= MAX_TRACKED_PLAYERS) return completed(Status.BUSY);
            if (manual) {
                long now = clock.nanoTime();
                Long last = manualTimes.get(playerId);
                if (last != null && now - last < MANUAL_COOLDOWN_NANOS) return completed(Status.RATE_LIMITED);
                manualTimes.entrySet().removeIf(entry -> now - entry.getValue() >= MANUAL_COOLDOWN_NANOS);
                if (manualTimes.size() >= MAX_TRACKED_PLAYERS) return completed(Status.BUSY);
                manualTimes.put(playerId, now);
            }
            inFlight.add(playerId);
        }
        CompletionStage<Result> result;
        try { result = request.get(); }
        catch (RuntimeException failure) { result = completed(Status.RETRYABLE_FAILURE); }
        return result.handle((value, failure) -> failure == null ? value : Result.of(Status.RETRYABLE_FAILURE))
                .whenComplete((value, failure) -> { synchronized (this) { inFlight.remove(playerId); } });
    }

    private static Result interpret(OperationTag expected, BookPort.Book book, OperationResult<BookPort.Delivery> result) {
        if (!result.tag().equals(expected)) return Result.of(Status.STALE_SCOPE);
        if (result.outcome() != OperationResult.Outcome.VERIFIED || result.value().isEmpty()) {
            return Result.of(result.outcome() == OperationResult.Outcome.REJECTED ? Status.STALE_SCOPE : Status.RETRYABLE_FAILURE);
        }
        Status status = switch (result.value().orElseThrow()) {
            case DELIVERED -> Status.DELIVERED;
            case INVENTORY_FULL -> Status.INVENTORY_FULL;
            case OFFLINE -> Status.OFFLINE;
        };
        return new Result(status, Optional.of(book));
    }

    private static CompletionStage<Result> completed(Status status) { return CompletableFuture.completedFuture(Result.of(status)); }
}
