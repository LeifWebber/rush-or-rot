package dev.rushorrot.lobby;

import dev.rushorrot.player.ProfileLookup;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;

/**
 * The person stands' skin lookups (design 自定义假人 2.1): everyone on a stand asked about once when a lobby is
 * installed (the server's start included) and again every {@link #REFRESH_TICKS} server ticks, one after another so
 * each is given {@link ProfileLookup#EACH_SECONDS} of its own on the lookups' one thread. What was found is kept on
 * the server thread until the next lobby; a lookup that finds nobody keeps the last found.
 */
final class PersonLookups {
    /** Half an hour of server ticks between refreshes. */
    static final int REFRESH_TICKS = 30 * 60 * 20;
    private static volatile int refreshTicks = REFRESH_TICKS;

    /** Refreshes every {@code ticks} from the next lobby on; 0 or less restores {@link #REFRESH_TICKS}. Tests only. */
    static void refreshEvery(int ticks) { refreshTicks = ticks > 0 ? ticks : REFRESH_TICKS; }

    private final Map<PersonSkins.Key, ProfileLookup.Found> found = new HashMap<>();
    /** Whoever has been answered about at least once since the lobby was installed, found or not. */
    private final Set<PersonSkins.Key> answered = new HashSet<>();
    /** Bumped by every new lobby, so an answer for an older one is ignored. */
    private long lobby;
    private boolean running;
    private int nextAt;
    private int every = REFRESH_TICKS;

    /** A new lobby: forgets everything and asks again at the next {@link #tick}. */
    void reset(int now) {
        found.clear(); answered.clear();
        lobby++; running = false; nextAt = now; every = refreshTicks;
    }

    /**
     * Starts a refresh of {@code keys} when one is due and the last has finished. Answers are put in on the server
     * thread unless {@code closed} by then.
     */
    void tick(MinecraftServer server, int now, Collection<PersonSkins.Key> keys, BooleanSupplier closed) {
        if (running || now < nextAt) return;
        nextAt = now + every;
        if (keys.isEmpty()) return;
        running = true;
        long asked = lobby;
        var lookup = ProfileLookup.of(server);
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (var key : List.copyOf(keys)) {
            chain = chain.thenCompose(ignored -> ask(lookup, key)).thenAccept(answer -> server.execute(() -> {
                if (closed.getAsBoolean() || asked != lobby) return;
                answer.ifPresent(f -> found.put(key, f));
                answered.add(key);
            }));
        }
        chain.whenComplete((ignored, error) -> server.execute(() -> { if (asked == lobby) running = false; }));
    }

    private static CompletableFuture<Optional<ProfileLookup.Found>> ask(ProfileLookup lookup, PersonSkins.Key key) {
        return key.id() != null ? lookup.byId(key.id()) : lookup.skinByName(key.account());
    }

    /** The latest found about {@code key}; null before anything was. */
    ProfileLookup.Found found(PersonSkins.Key key) { return key == null ? null : found.get(key); }

    /** Whether {@code key} has been answered about since the lobby was installed; true for nobody to ask about. */
    boolean answered(PersonSkins.Key key) { return key == null || answered.contains(key); }
}
