package dev.hardrush.player;

import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.record.PlayerSkins;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finding players who may not be online, by account name or UUID, with their skin now: the one way the server asks,
 * for a publish crediting players by name (design 作者展位 2.3 step 3) and the camp's credit stands refreshing skins by
 * UUID (3.2).
 *
 * <p>The questions behind it ({@link Resolver}) block, and vanilla's also write {@code usercache.json}, which
 * concurrent lookups would race on. So they are only ever asked here: one at a time, on one shared worker thread, each
 * given {@link #EACH_SECONDS}, and a batch by name all together {@link #TOTAL_SECONDS}. Every answer arrives on that
 * thread or a timer's; the caller hands it to the server thread itself.
 *
 * <p>The resolver is vanilla's {@code ProfileResolver} on an online-mode server, nobody on an offline one, or what a
 * test put in {@link #override}, so a test never reaches Mojang.
 */
public final class ProfileLookup {
    /** A player found: {@code skin} null when the profile came without one. */
    public record Found(UUID id, PlayerSkin skin) {}

    /**
     * The blocking questions, only ever asked on the lookup thread. Each may throw: a failure counts as nobody found.
     * Either one a test leaves out finds nobody.
     */
    public interface Resolver {
        /** Who {@code account} is, if anybody. */
        default Optional<Found> byName(String account) { return Optional.empty(); }
        /** Who has the UUID {@code id}, with their skin now, if anybody. */
        default Optional<Found> byId(UUID id) { return Optional.empty(); }
    }

    /** Each question waits at most this long, and a batch by name at most {@link #TOTAL_SECONDS}. */
    public static final int EACH_SECONDS = 5, TOTAL_SECONDS = 30;

    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-workshop");
    /** Nobody to ask, as on an offline server. */
    private static final Resolver NOBODY = new Resolver() {};
    /** The one thread every question is asked on, across publishes and the camp's credit stands. */
    private static final Executor EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "HardRush credit lookup");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Resolver override;

    private final Resolver resolver;

    private ProfileLookup(Resolver resolver) { this.resolver = resolver; }

    /** The lookup on {@code server}: a test's resolver, else vanilla's, else nobody on an offline server. */
    public static ProfileLookup of(MinecraftServer server) {
        var overridden = override;
        return new ProfileLookup(overridden != null ? overridden : vanilla(server));
    }

    /** Replaces the resolver of every lookup made from now on; null restores vanilla's. Tests only. */
    public static void override(Resolver resolver) { override = resolver; }

    /**
     * Vanilla's own on an online-mode server: {@code ProfileResolver.fetchByName}, which asks the name service for the
     * UUID (through {@code usercache.json}) and the session service for the profile with its signed {@code textures};
     * {@code fetchById}, which asks the session service alone. An offline server has nobody to ask.
     */
    private static Resolver vanilla(MinecraftServer server) {
        if (!server.usesAuthentication()) return NOBODY;
        var profiles = server.services().profileResolver();
        return new Resolver() {
            @Override public Optional<Found> byName(String account) {
                return profiles.fetchByName(account).map(profile -> new Found(profile.id(), PlayerSkins.of(profile)));
            }
            @Override public Optional<Found> byId(UUID id) {
                return profiles.fetchById(id).map(profile -> new Found(profile.id(), PlayerSkins.of(profile)));
            }
        };
    }

    /** Whether anybody can be asked: false on an offline server, where every lookup finds nobody at once. */
    public boolean enabled() { return resolver != NOBODY; }

    /** Who has the UUID {@code id}, within {@link #EACH_SECONDS}; nobody on a failure. Never completes exceptionally. */
    public CompletableFuture<Optional<Found>> byId(UUID id) {
        Objects.requireNonNull(id);
        if (!enabled()) return CompletableFuture.completedFuture(Optional.empty());
        return ask(() -> resolver.byId(id), id);
    }

    /**
     * Looks {@code accounts} up one after another, each given {@link #EACH_SECONDS} and all together
     * {@link #TOTAL_SECONDS}: by lower-cased account, whoever was found in time. Once the time is up no further name
     * is asked; one already being asked cannot be stopped, and its answer is ignored. Never completes exceptionally.
     */
    public CompletableFuture<Map<String, Found>> byNames(List<String> accounts) {
        if (!enabled() || accounts.isEmpty()) return CompletableFuture.completedFuture(Map.of());
        var found = new HashMap<String, Found>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_SECONDS);
        var result = new CompletableFuture<Map<String, Found>>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (var account : accounts.stream().distinct().toList()) {
            chain = chain.thenCompose(ignored -> {
                if (result.isDone() || System.nanoTime() >= deadline) return CompletableFuture.completedFuture(null);
                return ask(() -> resolver.byName(account), account)
                        .thenAccept(answer -> answer.ifPresent(f -> { synchronized (found) { found.put(account.toLowerCase(Locale.ROOT), f); } }));
            });
        }
        chain.whenComplete((ignored, error) -> { synchronized (found) { result.complete(Map.copyOf(found)); } });
        return result.completeOnTimeout(null, TOTAL_SECONDS, TimeUnit.SECONDS)
                .handle((done, error) -> { synchronized (found) { return done != null ? done : Map.copyOf(found); } });
    }

    /**
     * One blocking question on the lookup thread, answered within {@link #EACH_SECONDS} or as nothing; a failure is
     * nothing too. A question still queued when its time is up is never asked.
     */
    private static CompletableFuture<Optional<Found>> ask(Supplier<Optional<Found>> question, Object about) {
        long asked = System.nanoTime(), limit = TimeUnit.SECONDS.toNanos(EACH_SECONDS);
        return CompletableFuture.supplyAsync(() -> System.nanoTime() - asked >= limit ? Optional.<Found>empty() : question.get(), EXECUTOR)
                .completeOnTimeout(Optional.empty(), EACH_SECONDS, TimeUnit.SECONDS)
                .exceptionally(error -> {
                    LOGGER.warn("查找署名玩家 {} 失败：{}", about, error.toString());
                    return Optional.empty();
                })
                .thenApply(answer -> answer == null ? Optional.<Found>empty() : answer);
    }
}
