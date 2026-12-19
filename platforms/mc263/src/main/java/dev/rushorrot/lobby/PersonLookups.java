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
 * the server thread until the next lobby, with the tick it arrived at; a lookup that finds nobody keeps the last found.
 */
final class PersonLookups {
    /** Half an hour of server ticks between refreshes. */
    static final int REFRESH_TICKS = 30 * 60 * 20;
    private static volatile int refreshTicks = REFRESH_TICKS;

    /** Refreshes every {@code ticks} from the next lobby on; 0 or less restores {@link #REFRESH_TICKS}. Tests only. */
    static void refreshEvery(int ticks) { refreshTicks = ticks > 0 ? ticks : REFRESH_TICKS; }

    private record Answer(ProfileLookup.Found found, int at) {}

    private final Map<PersonSkins.Key, Answer> found = new HashMap<>();
    /** Whoever has been answered about at least once since the lobby was installed, found or not. */
    private final Set<PersonSkins.Key> answered = new HashSet<>();
    /**
     * Whom the lookups moved on from, to whom they ask about instead ({@link #adopt}): an answer still on its way for
     * the former when they moved on counts for the latter.
     */
    private final Map<PersonSkins.Key, PersonSkins.Key> moved = new HashMap<>();
    /**
     * Bumped by every new lobby, so an answer for an older one is ignored and its questions not yet asked are never
     * asked; read on the lookups' thread too.
     */
    private volatile long lobby;
    private boolean running;
    private int nextAt;
    private int every = REFRESH_TICKS;

    /** A new lobby: forgets everything and asks again at the next {@link #tick}. */
    void reset(int now) {
        found.clear(); answered.clear(); moved.clear();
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
            chain = chain.thenCompose(ignored -> asked != lobby || closed.getAsBoolean() ? CompletableFuture.<Optional<ProfileLookup.Found>>completedFuture(null) : ask(lookup, key))
                    .thenAccept(answer -> {
                        if (answer != null) server.execute(() -> {
                            if (!closed.getAsBoolean() && asked == lobby) put(key, answer.orElse(null), server.getTickCount());
                        });
                    });
        }
        chain.whenComplete((ignored, error) -> server.execute(() -> { if (asked == lobby) running = false; }));
    }

    private static CompletableFuture<Optional<ProfileLookup.Found>> ask(ProfileLookup lookup, PersonSkins.Key key) {
        return key.id() != null ? lookup.byId(key.id()) : lookup.skinByName(key.account());
    }

    /**
     * An answer about {@code key} at tick {@code at}: {@code found}, or nobody when null, which keeps the last found.
     * One asked before {@code key} was {@link #adopt adopted} as somebody else is theirs too.
     */
    void put(PersonSkins.Key key, ProfileLookup.Found found, int at) {
        var answer = found == null ? null : new Answer(found, at);
        keep(key, answer);
        var now = moved.get(key);
        if (now != null) keep(now, same(now, answer) ? answer : null);
    }

    /**
     * {@code from} is asked about as {@code to} from now on. What was had about {@code from} is {@code to}'s as well,
     * and so is an answer about {@code from} still on its way, the later had of two skins staying: two stands may ask
     * about one player, one by name and one by UUID. Only what names the same player counts when {@code to} is a UUID:
     * the name may have turned out to be somebody else's.
     */
    void adopt(PersonSkins.Key from, PersonSkins.Key to) {
        if (from == null || from.equals(to)) return;
        moved.put(from, to);
        var had = found.get(from);
        if (answered.contains(from)) keep(to, same(to, had) ? had : null);
    }

    private void keep(PersonSkins.Key key, Answer answer) {
        if (answer != null) found.merge(key, answer, (had, got) -> got.at() >= had.at() ? got : had);
        answered.add(key);
    }

    private static boolean same(PersonSkins.Key key, Answer answer) {
        return answer != null && (key.id() == null || key.id().equals(answer.found().id()));
    }

    /** The latest found about {@code key}; null before anything was. */
    ProfileLookup.Found found(PersonSkins.Key key) {
        var answer = key == null ? null : found.get(key);
        return answer == null ? null : answer.found();
    }

    /** The latest skin found about {@code key} with the tick it arrived at; null before one was. */
    PersonSkins.Dated skin(PersonSkins.Key key) {
        var answer = key == null ? null : found.get(key);
        return answer == null || answer.found().skin() == null ? null : new PersonSkins.Dated(answer.found().skin(), answer.at());
    }

    /** Whether {@code key} has been answered about since the lobby was installed; true for nobody to ask about. */
    boolean answered(PersonSkins.Key key) { return key == null || answered.contains(key); }
}
