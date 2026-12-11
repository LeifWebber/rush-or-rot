package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.record.HonourRoll;
import dev.rushorrot.notice.ClientEffects;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.ClientLevelLoad;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The champion's coronation in camp (issue #131): the first time the reigning champion stands in camp after winning, a
 * dragon egg spins across their screen as a totem would ({@link ClientEffects#totemPop}) to the challenge-complete chime,
 * while everyone else in camp hears a bell and reads who took the podium, and everyone in camp, the champion too, sees
 * lightning strike every {@link LobbyFunction#PODIUM} point, where their statue now stands. Once per title, a defence
 * included: a ledger in the records keeps
 * each (round, champion) played, so neither a reconnect nor a restart plays it again.
 *
 * <p>There is no single "back in camp" event (a login, the celebration's evacuation and a revival all arrive
 * differently), so this converges every tick instead, like {@link CampHonours}: whenever the champion of the
 * {@link CampHonourRoll} has not been crowned yet and stands in camp as a {@link PlayerProfiles#campHumanBody camp human
 * body} whose client has finished loading for a second, it plays. The roll is read again whenever the records change, so
 * a winner an administrator verifies later is crowned on their next return; a round whose winner is still unverified
 * crowns nobody. Main thread only.
 */
public final class CampCrowning {
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-lobby");
    /** How long a loaded camp body stands before the ceremony: the arrival's own screen changes are over by then. */
    static final int SETTLE_TICKS = 20;
    /** A failed ledger read is asked again after this long. */
    private static final int RETRY_TICKS = 100;
    private static final Map<MinecraftServer, CampCrowning> SERVICES = new IdentityHashMap<>();

    /** Which ceremonies were played, kept in the records. */
    public interface Ledger {
        CompletionStage<Boolean> played(UUID round, UUID player);
        /** Records the ceremony just played; a failure only means it may play once more after a restart. */
        CompletionStage<?> record(UUID round, UUID player);
    }

    private enum State { UNKNOWN, ASKING, DUE, DONE }

    private final MinecraftServer server;
    private final Ledger production;
    private Ledger ledger;
    /** The crown looked after now: the roll's, as last seen. */
    private HonourRoll.Crown crown;
    private State state = State.UNKNOWN;
    /** Bumped whenever {@link #crown} changes, so a late ledger answer for an earlier crown is ignored. */
    private long generation;
    private int retryAt;
    /**
     * Ceremonies played since the server started. The ledger write is asynchronous: until it lands, this alone keeps a
     * ceremony from playing twice. After a restart the ledger answers.
     */
    private final Set<HonourRoll.Crown> played = new HashSet<>();
    /** The body waiting out {@link #SETTLE_TICKS}, on its connection, since this tick. */
    private ServerPlayer settling;
    private Object settlingConnection;
    private int settlingSince;

    private CampCrowning(MinecraftServer server, Ledger ledger) {
        this.server = server; production = Objects.requireNonNull(ledger); this.ledger = production;
    }

    public static void configure(MinecraftServer server, Ledger ledger) { SERVICES.put(server, new CampCrowning(server, ledger)); }
    public static void unconfigure(MinecraftServer server) { SERVICES.remove(server); }

    /** Server thread, every tick. */
    public static void tick(MinecraftServer server) {
        var service = SERVICES.get(server);
        if (service != null) service.run();
    }

    /**
     * Test seam: where the ledger is read and written; {@code null} restores the records. Forgets what was played in
     * memory and asks the ledger again. Real crowns need settled rounds with a dragon kill.
     */
    public static void useLedger(MinecraftServer server, Ledger replacement) {
        var service = SERVICES.get(server);
        if (service == null) throw new IllegalStateException("Crowning is not configured");
        service.ledger = replacement == null ? service.production : replacement;
        service.played.clear();
        service.follow(null);
    }

    private void run() {
        var target = CampHonourRoll.of(server).crown().orElse(null);
        if (!Objects.equals(target, crown)) follow(target);
        if (crown == null) return;
        switch (state) {
            case UNKNOWN -> { if (server.getTickCount() >= retryAt) ask(); }
            case DUE -> converge();
            case ASKING, DONE -> {}
        }
    }

    private void follow(HonourRoll.Crown target) {
        crown = target;
        generation++;
        state = target != null && played.contains(target) ? State.DONE : State.UNKNOWN;
        retryAt = 0;
        settling = null; settlingConnection = null;
    }

    private void ask() {
        state = State.ASKING;
        long asked = generation;
        var asking = crown;
        CompletionStage<Boolean> answer;
        try { answer = ledger.played(asking.roundId(), asking.playerId()); }
        catch (RuntimeException error) { answer = CompletableFuture.failedFuture(error); }
        answer.whenComplete((value, error) -> {
            Runnable apply = () -> {
                if (asked != generation || SERVICES.get(server) != this) return;
                if (error != null || value == null) {
                    LOGGER.debug("The camp could not read the crown ledger yet", error);
                    state = State.UNKNOWN; retryAt = server.getTickCount() + RETRY_TICKS;
                    return;
                }
                if (value) played.add(asking);
                state = value ? State.DONE : State.DUE;
            };
            if (server.isSameThread()) apply.run(); else server.execute(apply);
        });
    }

    private void converge() {
        var player = server.getPlayerList().getPlayer(crown.playerId());
        if (player == null || !ready(player)) { settling = null; settlingConnection = null; return; }
        if (settling != player || settlingConnection != player.connection) {
            settling = player; settlingConnection = player.connection; settlingSince = server.getTickCount();
            return;
        }
        if (server.getTickCount() - settlingSince >= SETTLE_TICKS) play(player);
    }

    /**
     * In camp as its human body, alive, with the camp on screen, and with nothing in the main hand that would take the
     * egg's place in the pop (a revival totem is a native totem of undying): the ceremony waits, without a word, until
     * the hand is switched.
     */
    private static boolean ready(ServerPlayer player) {
        return player.isAlive() && PlayerProfiles.campHumanBody(player) && LobbyWorld.isLobby(player.level())
                && ClientLevelLoad.loaded(player) && ClientEffects.canTotemPop(player);
    }

    private void play(ServerPlayer champion) {
        var crowned = crown;
        played.add(crowned);
        state = State.DONE;
        settling = null; settlingConnection = null;
        // ready() checked this tick that the pop can show the egg.
        ClientEffects.totemPop(champion, new ItemStack(Items.DRAGON_EGG));
        ClientEffects.sound(champion, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.PLAYERS, 1f, 1f);
        String line = Notices.name(champion.getScoreboardName()) + " 登上了冠军台";
        var lobby = LobbyWorld.open(server);
        var podiums = lobby.ready() ? lobby.plan().points(LobbyFunction.PODIUM) : List.<Point>of();
        for (var other : server.getPlayerList().getPlayers()) {
            if (!LobbyWorld.isLobby(other.level())) continue;
            // Only the client draws the bolt and plays its thunder: no fire, no damage, nothing struck.
            for (var podium : podiums) ClientEffects.lightning(other, LobbyWorld.position(podium));
            if (other == champion) continue;
            // The native bell's ring, where each listener stands: the whole camp hears it alike.
            ClientEffects.sound(other, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 1f, 1f);
            Notices.hint(other, line);
        }
        LOGGER.info("Crowned {} for round {} in camp", crowned.playerId(), crowned.roundId());
        CompletionStage<?> written;
        try { written = ledger.record(crowned.roundId(), crowned.playerId()); }
        catch (RuntimeException error) { written = CompletableFuture.failedFuture(error); }
        written.whenComplete((ignored, error) -> {
            if (error != null) LOGGER.warn("The crown ceremony of {} for round {} was not recorded; it may play again after a restart",
                    crowned.playerId(), crowned.roundId(), error);
        });
    }
}
