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
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finding the players a publish credits by player name (design 作者展位 2.3 step 3): their UUID and skin. Blocking, so
 * only ever called off the server thread ({@link #findAll}). The server's is {@link #vanilla}; a test puts its own in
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
     * Looks every one of {@code accounts} up at once off the server thread, each given {@link #EACH_SECONDS} and all
     * together {@link #TOTAL_SECONDS}: by lower-cased account, whoever was found in time. Never completes
     * exceptionally.
     */
    static CompletableFuture<Map<String, Found>> findAll(CreditLookup lookup, List<String> accounts) {
        if (lookup == NONE || accounts.isEmpty()) return CompletableFuture.completedFuture(Map.of());
        Executor pool = Util.nonCriticalIoPool();
        var found = new HashMap<String, Found>();
        var each = accounts.stream().distinct().map(account -> CompletableFuture.supplyAsync(() -> lookup.find(account), pool)
                .completeOnTimeout(Optional.empty(), EACH_SECONDS, TimeUnit.SECONDS)
                .exceptionally(error -> {
                    Log.LOGGER.warn("查找署名玩家 {} 失败：{}", account, error.toString());
                    return Optional.empty();
                })
                .thenAccept(result -> result.ifPresent(f -> { synchronized (found) { found.put(account.toLowerCase(Locale.ROOT), f); } })))
                .toArray(CompletableFuture[]::new);
        return CompletableFuture.allOf(each).completeOnTimeout(null, TOTAL_SECONDS, TimeUnit.SECONDS)
                .handle((ignored, error) -> { synchronized (found) { return Map.copyOf(found); } });
    }

    /** Where {@link #findAll} reports failures. */
    final class Log {
        private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-workshop");
        private Log() {}
    }
}
