package dev.rushorrot.notice;

import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.RoundSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Who of a round hears a round message: its participants still playing (humans and monsters), connected (one still
 * entering included), not withdrawn or disqualified, online on this server and not an administrative spectator.
 * Callers narrow it by participant ({@link #humans}, {@link #monsters}) and send through {@link Notices} one by one.
 */
public final class RoundAudience {
    private RoundAudience() {}

    /** Everyone of {@code round} still playing. */
    public static List<ServerPlayer> of(MinecraftServer server, RoundSnapshot round) { return of(server, round, p -> true); }

    /** Everyone of {@code round} still playing whose committed participant {@code who} accepts. */
    public static List<ServerPlayer> of(MinecraftServer server, RoundSnapshot round, Predicate<Participant> who) {
        var players = new ArrayList<ServerPlayer>();
        for (var p : round.participants().values()) {
            if (!p.connected() || p.role().isExcluded() || !who.test(p)) continue;
            var player = server.getPlayerList().getPlayer(p.id());
            if (player != null && !dev.rushorrot.player.PlayerProfiles.isAdministrativeSpectator(player)) players.add(player);
        }
        return players;
    }

    /** The round's active humans still playing. */
    public static List<ServerPlayer> humans(MinecraftServer server, RoundSnapshot round) {
        return of(server, round, p -> p.role().isActiveHuman());
    }

    /** The round's monsters still playing, in camp or out hunting. */
    public static List<ServerPlayer> monsters(MinecraftServer server, RoundSnapshot round) {
        return of(server, round, p -> p.role().isMonster());
    }
}
