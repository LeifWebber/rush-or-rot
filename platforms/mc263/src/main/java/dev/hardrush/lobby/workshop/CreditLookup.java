package dev.hardrush.lobby.workshop;

import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.record.PlayerSkins;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finding the players a publish credits by player name (design 作者展位 2.3 step 3): their UUID and skin. Blocking, so
 * only ever called off the server thread, one name at a time on one shared thread ({@link #findAll}). The server's is {@link #vanilla}; a test puts its own in
 * {@link #override} so it never reaches Mojang.
 */
@FunctionalInterface
public interface CreditLookup {
    /** A player found: {@code skin} null when the profile came without one. */
    record Found(UUID id, PlayerSkin skin) {}

    /** Who {@code account} is, if anybody. May block and may throw: {@link #findAll} treats a failure as not found. */
    Optional<Found> find(String account);

    /** Finds nobody, as on an offline server. */
    CreditLookup NONE = account -> Optional.empty();

    /** Each name waits at most this long, and the whole lookup at most {@link #TOTAL_SECONDS}. */
    int EACH_SECONDS = 5, TOTAL_SECONDS = 30;

    /**
     * Vanilla's own lookup on an online-mode server: {@code ProfileResolver.fetchByName}, which asks the name service
     * for the UUID (through {@code usercache.json}) and the session service for the profile with its signed
     * {@code textures}. An offline server has nobody to ask: {@link #NONE}.
     */
    static CreditLookup vanilla(MinecraftServer server) {
        if (!server.usesAuthentication()) return NONE;
        var resolver = server.services().profileResolver();
        return account -> resolver.fetchByName(account).map(profile -> new Found(profile.id(), PlayerSkins.of(profile)));
    }

    /** What the server's publishes use; null for {@link #vanilla}. Tests only. */
    final class Holder {
        private static volatile CreditLookup lookup;
        private Holder() {}
    }

    /** Replaces the lookup of every publish started from now on; null restores {@link #vanilla}. Tests only. */
    static void override(CreditLookup lookup) { Holder.lookup = lookup; }

    /** The lookup a publish on {@code server} uses. */
    static CreditLookup of(MinecraftServer server) {
        var overridden = Holder.lookup;
        return overridden != null ? overridden : vanilla(server);
    }

    /**
     * Looks {@code accounts} up one after another on {@link #executor}, each given {@link #EACH_SECONDS} and all
     * together {@link #TOTAL_SECONDS}: by lower-cased account, whoever was found in time. Once the time is up no
     * further name is asked; one already being asked cannot be stopped, and its answer is ignored. Never completes
     * exceptionally.
     */
    static CompletableFuture<Map<String, Found>> findAll(CreditLookup lookup, List<String> accounts) {
        if (lookup == NONE || accounts.isEmpty()) return CompletableFuture.completedFuture(Map.of());
        var found = new HashMap<String, Found>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_SECONDS);
        var result = new CompletableFuture<Map<String, Found>>();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (var account : accounts.stream().distinct().toList()) {
            chain = chain.thenCompose(ignored -> {
                if (result.isDone() || System.nanoTime() >= deadline) return CompletableFuture.completedFuture(null);
                return ask(() -> lookup.find(account), account)
                        .thenAccept(answer -> answer.ifPresent(f -> { synchronized (found) { found.put(account.toLowerCase(Locale.ROOT), f); } }));
            });
        }
        chain.whenComplete((ignored, error) -> { synchronized (found) { result.complete(Map.copyOf(found)); } });
        return result.completeOnTimeout(null, TOTAL_SECONDS, TimeUnit.SECONDS)
                .handle((done, error) -> { synchronized (found) { return done != null ? done : Map.copyOf(found); } });
    }

    /**
     * One blocking question on {@link #executor}, answered within {@link #EACH_SECONDS} or as nothing; a failure is
     * nothing too. A question still queued when its time is up is never asked.
     */
    static <T> CompletableFuture<Optional<T>> ask(java.util.function.Supplier<Optional<T>> question, Object about) {
        long asked = System.nanoTime(), limit = TimeUnit.SECONDS.toNanos(EACH_SECONDS);
        return CompletableFuture.supplyAsync(() -> System.nanoTime() - asked >= limit ? Optional.<T>empty() : question.get(), executor())
                .completeOnTimeout(Optional.empty(), EACH_SECONDS, TimeUnit.SECONDS)
                .exceptionally(error -> {
                    Log.LOGGER.warn("查找署名玩家 {} 失败：{}", about, error.toString());
                    return Optional.empty();
                })
                .thenApply(answer -> answer == null ? Optional.<T>empty() : answer);
    }

    /**
     * The one thread every question about credited players is asked on, across publishes and the camp's credit
     * stands: vanilla's profile lookups also write {@code usercache.json}, which concurrent lookups would race on.
     */
    static Executor executor() { return Log.EXECUTOR; }

    /** Where {@link #findAll} reports failures, and the thread lookups run on. */
    final class Log {
        private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-workshop");
        private static final Executor EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor(task -> {
            var thread = new Thread(task, "HardRush credit lookup");
            thread.setDaemon(true);
            return thread;
        });
        private Log() {}
    }
}
