package dev.rushorrot.player;

import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.record.PlayerSkins;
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
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finding players who may not be online, by account name or UUID, with their skin now: the one way the server asks,
 * for a publish crediting players by name (design 作者展位 2.3 step 3) and the camp's person stands refreshing skins
 * (design 自定义假人 2.1).
 *
 * <p>The questions behind it ({@link Resolver}) block, and vanilla's also write {@code usercache.json}, which
 * concurrent lookups would race on. So they are only ever asked here: one at a time, on one shared worker thread, each
 * given {@link #EACH_SECONDS}, and a batch by name all together {@link #TOTAL_SECONDS}. Callers may not assume which
 * thread an answer arrives on (one with nobody to ask is complete at once), and hand it to the server thread themselves.
 *
 * <p>The resolver is vanilla's {@code ProfileResolver} on an online-mode server; on an offline one nobody is asked who a
 * player is, but a skin is still asked of Mojang by name ({@link #skinByName}); or what a test put in {@link #override},
 * so a test never reaches Mojang.
 */
public final class ProfileLookup {
    /** A player found: {@code skin} null when the profile came without one. */
    public record Found(UUID id, PlayerSkin skin) {}

    /** The version of the random UUIDs Mojang gives accounts. */
    private static final int MOJANG_VERSION = 4;

    /**
     * Whether {@code id} can be a Mojang account's, so an online server can know a player by it: only a version 4
     * UUID. An offline server's players have the version 3 UUIDs vanilla derives from their names
     * ({@code UUIDUtil.createOfflinePlayerUUID}), which no session service knows and nobody logs in with online.
     */
    public static boolean isMojangId(UUID id) { return id != null && id.version() == MOJANG_VERSION; }

    /**
     * The blocking questions, only ever asked on the lookup thread: who an account name is, who has a UUID with their
     * skin now, and whose Mojang account has a name with its skin now ({@code skinByName}: on an online server the same
     * as {@code byName}; on an offline one Mojang's, whose UUID is not the server's player of that name). Each may
     * throw: a failure counts as nobody found. A null one has nobody to ask that way, and every lookup that way finds
     * nobody at once, never queued behind the other ways'.
     */
    public record Resolver(Function<String, Optional<Found>> byName, Function<UUID, Optional<Found>> byId,
            Function<String, Optional<Found>> skinByName) {
        /** Nobody to ask any way. */
        public static final Resolver NOBODY = new Resolver(null, null, null);

        /** Asking for a skin by name the same way as who a name is, as an online server and most tests do. */
        public Resolver(Function<String, Optional<Found>> byName, Function<UUID, Optional<Found>> byId) { this(byName, byId, byName); }
    }

    /** Each question waits at most this long, and a batch by name at most {@link #TOTAL_SECONDS}. */
    public static final int EACH_SECONDS = 5, TOTAL_SECONDS = 30;

    private static final Logger LOGGER = LoggerFactory.getLogger("ror-workshop");
    /** The one thread every question is asked on, across publishes and the camp's credit stands. */
    private static final Executor EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "Rush or Rot credit lookup");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile Resolver override;

    private final Resolver resolver;

    private ProfileLookup(Resolver resolver) { this.resolver = resolver; }

    /**
     * The lookup on {@code server}: a test's resolver, else vanilla's ({@link #vanilla}: on an offline server it still
     * asks Mojang for a skin by name, but nobody who a player is or who has a UUID).
     */
    public static ProfileLookup of(MinecraftServer server) {
        var overridden = override;
        return new ProfileLookup(overridden != null ? overridden : vanilla(server));
    }

    /** A lookup asking {@code resolver}, never the server's; for tests of what is built on lookups. */
    public static ProfileLookup using(Resolver resolver) { return new ProfileLookup(Objects.requireNonNull(resolver)); }

    /** Replaces the resolver of every lookup made from now on; null restores vanilla's. Tests only. */
    public static void override(Resolver resolver) { override = resolver; }

    /**
     * Vanilla's own on an online-mode server: {@code ProfileResolver.fetchByName}, which asks the name service for the
     * UUID (through {@code usercache.json}) and the session service for the profile with its signed {@code textures};
     * {@code fetchById}, which asks the session service alone.
     *
     * <p>An offline server asks nobody who a player is, but still asks Mojang for a skin by name. Not through
     * {@code fetchByName}: on an offline server vanilla's name cache answers any name it does not find, and every name
     * that has logged in, with the offline UUID derived from the name ({@code CachedUserNameToIdResolver} with
     * {@code resolveOfflineUsers}, which {@code DedicatedServer} turns on without authentication), and the session
     * service knows no such UUID. So the name goes to Mojang's profile repository itself
     * ({@code GameProfileRepository.findProfileByName}, which {@code Services.create} builds whatever the online mode
     * and which never touches {@code usercache.json}), and the UUID it answers to the session service
     * ({@code ProfileResolver.fetchById}) for the skin.
     */
    private static Resolver vanilla(MinecraftServer server) {
        var services = server.services();
        var profiles = services.profileResolver();
        Function<UUID, Optional<Found>> byId = id -> profiles.fetchById(id).map(profile -> new Found(profile.id(), PlayerSkins.of(profile)));
        if (server.usesAuthentication())
            return new Resolver(account -> profiles.fetchByName(account).map(profile -> new Found(profile.id(), PlayerSkins.of(profile))), byId);
        var repository = services.profileRepository();
        if (repository == null) return Resolver.NOBODY; // A GameTest server has no services at all.
        return new Resolver(null, null, account -> repository.findProfileByName(account).flatMap(found -> byId.apply(found.id())));
    }

    /**
     * Whether a player name can be found as the Mojang player it names, so a found UUID is somebody's identity: true
     * on an online server (and wherever a test answers), false on an offline one, whose UUIDs are its own.
     */
    public boolean identifies() { return resolver.byName() != null; }

    /** Who has the UUID {@code id}, within {@link #EACH_SECONDS}; nobody on a failure. Never completes exceptionally. */
    public CompletableFuture<Optional<Found>> byId(UUID id) {
        Objects.requireNonNull(id);
        var question = resolver.byId();
        if (question == null) return CompletableFuture.completedFuture(Optional.empty());
        return ask(() -> question.apply(id), id);
    }

    /**
     * The skin of the Mojang account named {@code account} now, within {@link #EACH_SECONDS}; nobody on a failure or a
     * name no Mojang account could have. On an online server the UUID found is the player of that name, as
     * {@link #byNames} finds them; on an offline one it is only where the skin came from, never the server's player of
     * that name. Never completes exceptionally.
     */
    public CompletableFuture<Optional<Found>> skinByName(String account) {
        var question = resolver.skinByName();
        if (question == null || !net.minecraft.util.StringUtil.isValidPlayerName(account)) return CompletableFuture.completedFuture(Optional.empty());
        return ask(() -> question.apply(account), account);
    }

    /**
     * What a batch found ({@link #find}): by lower-cased account name, and by UUID. Whoever is in neither was not found
     * in time.
     */
    public record Answers(Map<String, Found> byName, Map<UUID, Found> byId) {
        public static final Answers NONE = new Answers(Map.of(), Map.of());

        public Answers { byName = Map.copyOf(byName); byId = Map.copyOf(byId); }

        /** Who the account {@code account} turned out to be; null when nobody was found. */
        public Found named(String account) { return account == null ? null : byName.get(account.toLowerCase(Locale.ROOT)); }
    }

    /**
     * Looks {@code accounts} up one after another, each given {@link #EACH_SECONDS} and all together
     * {@link #TOTAL_SECONDS}: by lower-cased account, whoever was found in time. Once the time is up no further name
     * is asked; one already being asked cannot be stopped, and its answer is ignored. Never completes exceptionally.
     */
    public CompletableFuture<Map<String, Found>> byNames(List<String> accounts) {
        return find(accounts, List.of()).thenApply(Answers::byName);
    }

    /**
     * One batch of questions, as a publish asks them for its credits and figures together: {@code accounts} by name,
     * then {@code ids} by UUID, one after another, each asked once however often it is listed (names regardless of
     * case), each given {@link #EACH_SECONDS} and all together {@link #TOTAL_SECONDS}. Once the time is up nothing more
     * is asked; a question already being asked cannot be stopped, and its answer is ignored. A way nobody can be asked
     * ({@link Resolver}) finds nobody that way. Never completes exceptionally.
     */
    public CompletableFuture<Answers> find(List<String> accounts, List<UUID> ids) {
        var nameQuestion = resolver.byName();
        var idQuestion = resolver.byId();
        var names = nameQuestion == null ? List.<String>of() : distinctNames(accounts);
        var uuids = idQuestion == null ? List.<UUID>of() : ids.stream().distinct().toList();
        if (names.isEmpty() && uuids.isEmpty()) return CompletableFuture.completedFuture(Answers.NONE);
        var byName = new HashMap<String, Found>();
        var byId = new HashMap<UUID, Found>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TOTAL_SECONDS);
        var result = new CompletableFuture<Answers>();
        Supplier<Answers> sofar = () -> { synchronized (byName) { return new Answers(byName, byId); } };
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (var account : names) {
            chain = chain.thenCompose(ignored -> {
                if (result.isDone() || System.nanoTime() >= deadline) return CompletableFuture.completedFuture(null);
                return ask(() -> nameQuestion.apply(account), account)
                        .thenAccept(answer -> answer.ifPresent(f -> { synchronized (byName) { byName.put(account.toLowerCase(Locale.ROOT), f); } }));
            });
        }
        for (var id : uuids) {
            chain = chain.thenCompose(ignored -> {
                if (result.isDone() || System.nanoTime() >= deadline) return CompletableFuture.completedFuture(null);
                return ask(() -> idQuestion.apply(id), id)
                        .thenAccept(answer -> answer.ifPresent(f -> { synchronized (byName) { byId.put(id, f); } }));
            });
        }
        chain.whenComplete((ignored, error) -> result.complete(sofar.get()));
        return result.completeOnTimeout(null, TOTAL_SECONDS, TimeUnit.SECONDS)
                .handle((done, error) -> done != null ? done : sofar.get());
    }

    /** {@code accounts} once each regardless of case, the first spelling kept. */
    private static List<String> distinctNames(List<String> accounts) {
        var seen = new java.util.HashSet<String>();
        return accounts.stream().filter(a -> a != null && seen.add(a.toLowerCase(Locale.ROOT))).toList();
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
