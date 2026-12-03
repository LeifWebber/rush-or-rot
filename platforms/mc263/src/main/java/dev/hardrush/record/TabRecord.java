package dev.hardrush.record;

import java.util.Objects;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The server's fastest clear as it stood when the current round began, for the TAB list to race against. Read once per
 * round, the first time that round is shown (again after a restart); a later correction is not followed until the next
 * round. Until the read lands, and while no clear stands on the board, there is none. Server thread only.
 */
public final class TabRecord {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-records");
    /** A refused or failed read is tried again after this long. */
    private static final int RETRY_TICKS = 100;

    private final MinecraftServer server;
    private final Supplier<CompletionStage<OptionalLong>> source;
    private UUID round;
    private OptionalLong millis = OptionalLong.empty();
    private boolean known, reading;
    private int retryAt;

    /** {@code source} reads the fastest clear on the board in milliseconds, empty when the board is empty. */
    public TabRecord(MinecraftServer server, Supplier<CompletionStage<OptionalLong>> source) {
        this.server = Objects.requireNonNull(server); this.source = Objects.requireNonNull(source);
    }

    /** The record to show during {@code roundId}; starts its one read when that round is new. */
    public OptionalLong forRound(UUID roundId) {
        Objects.requireNonNull(roundId);
        if (!roundId.equals(round)) { round = roundId; millis = OptionalLong.empty(); known = false; retryAt = 0; }
        if (!known && !reading && server.getTickCount() >= retryAt) read(roundId);
        return millis;
    }

    private void read(UUID roundId) {
        reading = true;
        CompletionStage<OptionalLong> pending;
        try { pending = source.get(); }
        catch (RuntimeException error) { pending = CompletableFuture.failedFuture(error); }
        pending.whenComplete((value, error) -> {
            Runnable answer = () -> {
                reading = false;
                if (!roundId.equals(round)) return;
                if (error != null || value == null) {
                    LOGGER.debug("The TAB list could not read the server record yet", error);
                    retryAt = server.getTickCount() + RETRY_TICKS;
                    return;
                }
                millis = value; known = true;
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }
}
