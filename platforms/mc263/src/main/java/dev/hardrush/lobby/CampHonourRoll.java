package dev.hardrush.lobby;

import dev.hardrush.core.record.HonourRoll;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The camp's honour roll (past winners, the reigning champion, the fastest-clear record holders), read once for the
 * whole server and kept on the main thread, like the podium's champion ({@link LobbyPodium}): when the session opens,
 * and again whenever the records change ({@link LobbyInteractions#recordsChanged}). A read the session refuses (busy,
 * or not open) is tried again a few seconds later. Until the first read lands the roll is {@link HonourRoll#EMPTY}, so
 * nobody carries an honour they cannot be shown to have.
 */
public final class CampHonourRoll {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-lobby");
    /** A refused or failed read is tried again after this long. */
    private static final int RETRY_TICKS = 100;

    private final LobbyInteractions router;
    private final Supplier<CompletionStage<HonourRoll>> production;
    private Supplier<CompletionStage<HonourRoll>> source;
    private HonourRoll current = HonourRoll.EMPTY;
    /** Bumped whenever {@link #current} changes, so every surface showing it catches up once. */
    private long version;
    /** Bumped by every {@link #reload}; {@link #fetched} is the request the kept roll answers. */
    private long wanted = 1, fetched;
    private boolean reading;
    private int retryAt;
    private boolean closed;

    CampHonourRoll(LobbyInteractions router, Supplier<CompletionStage<HonourRoll>> source) {
        this.router = router; production = Objects.requireNonNull(source); this.source = production;
    }

    /** The kept roll of this server's camp; empty while no camp is configured or nothing has been read yet. */
    public static HonourRoll of(MinecraftServer server) {
        return LobbyInteractions.get(server).map(router -> router.honours().current()).orElse(HonourRoll.EMPTY);
    }

    /** The kept roll; {@link HonourRoll#EMPTY} before the first read lands. */
    public HonourRoll current() { return current; }

    /** Increases by one each time {@link #current} changes content; 0 until the first non-empty roll. */
    public long version() { return version; }

    /** The records may have changed: read the roll again on the next tick. */
    public void reload() { router.requireThread(); wanted++; retryAt = 0; }

    /**
     * Test seam: where the roll is read from; {@code null} restores the round session. Reads it again. Writing real
     * settled winners would take a whole round with a dragon kill.
     */
    public void useSource(Supplier<CompletionStage<HonourRoll>> replacement) {
        router.requireThread();
        source = replacement == null ? production : replacement;
        reload();
    }

    /** Starts a read when one is due and none is running. Server thread, every tick. */
    void tick(MinecraftServer server) {
        if (reading || fetched == wanted || server.getTickCount() < retryAt) return;
        reading = true;
        long asked = wanted;
        CompletionStage<HonourRoll> pending;
        try { pending = source.get(); }
        catch (RuntimeException error) { pending = CompletableFuture.failedFuture(error); }
        pending.whenComplete((value, error) -> {
            Runnable answer = () -> {
                if (closed) return;
                reading = false;
                if (error != null || value == null) {
                    LOGGER.debug("The camp could not read the honour roll yet", error);
                    retryAt = server.getTickCount() + RETRY_TICKS;
                    return;
                }
                if (asked == wanted) fetched = asked;
                if (!value.equals(current)) { current = value; version++; }
            };
            if (server.isSameThread()) answer.run(); else server.execute(answer);
        });
    }

    /** The interaction service is closing: a read still running is ignored when it answers. */
    void close() { closed = true; }
}
