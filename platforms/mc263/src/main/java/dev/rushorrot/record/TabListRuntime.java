package dev.rushorrot.record;

import dev.rushorrot.core.record.RoundTab;
import dev.rushorrot.core.round.RoundSnapshot;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Only the native header/footer packet is sent; vanilla player entries remain intact. The round runtime keeps one per
 * server ({@link #configure}); a test may build its own.
 */
public final class TabListRuntime {
    private record TabText(Component header, Component footer) {
        ClientboundTabListPacket packet() { return new ClientboundTabListPacket(header, footer); }
    }
    private static final Map<MinecraftServer, TabListRuntime> INSTANCES = new IdentityHashMap<>();
    private final Map<ServerGamePacketListenerImpl, TabText> displayed = new IdentityHashMap<>();
    public void close() { displayed.clear(); }
    private long lastRefresh = Long.MIN_VALUE;

    /** The round runtime's own for {@code server}, replacing any. */
    public static TabListRuntime configure(MinecraftServer server) {
        var tab = new TabListRuntime();
        INSTANCES.put(server, tab);
        return tab;
    }

    /** The round runtime stops: its own is closed and gone. */
    public static void unconfigure(MinecraftServer server) {
        var tab = INSTANCES.remove(server);
        if (tab != null) tab.close();
    }

    /** The round runtime's own for {@code server}; empty outside it. */
    public static Optional<TabListRuntime> get(MinecraftServer server) { return Optional.ofNullable(INSTANCES.get(server)); }

    public void refresh(MinecraftServer server, RoundSnapshot round, long endEntrants, String problem,
            java.util.OptionalLong serverRecord, boolean immediate) {
        long now = System.nanoTime();
        if (!immediate && lastRefresh != Long.MIN_VALUE && now - lastRefresh < 1_000_000_000L) return;
        lastRefresh = now;
        var text = RoundTab.from(round, endEntrants, problem, serverRecord);
        displayed.keySet().removeIf(connection -> server.getPlayerList().getPlayers().stream()
                .noneMatch(player -> player.connection == connection));
        String pact = dev.rushorrot.pact.DuskPactRuntime.tabLine(server).map(line -> "\n" + line).orElse("");
        for (var player : server.getPlayerList().getPlayers()) {
            var footer = Component.literal(text.footer() + pact);
            dev.rushorrot.bounty.BountyRuntime.tabLine(player, round).ifPresent(line -> footer.append("\n" + line));
            int audience = dev.rushorrot.observe.Observation.audience(player);
            if (audience > 0) footer.append("\n正在被 " + audience + " 名玩家观看");
            var personal = new TabText(Component.literal(text.header()), footer);
            if (personal.equals(displayed.get(player.connection))) continue;
            player.connection.send(personal.packet());
            displayed.put(player.connection, personal);
        }
    }

    /**
     * The packets that bring a client that has only the server's own state to what {@code observer}'s client is shown
     * in the player list's header and footer right now: the round runtime's text this connection was last sent; empty
     * before it was sent any. Server thread; it only reads, and sends nothing.
     */
    public static List<Packet<?>> restatement(ServerPlayer observer) {
        var tab = INSTANCES.get(observer.level().getServer());
        var text = tab == null ? null : tab.displayed.get(observer.connection);
        return text == null ? List.of() : List.of(text.packet());
    }
}
