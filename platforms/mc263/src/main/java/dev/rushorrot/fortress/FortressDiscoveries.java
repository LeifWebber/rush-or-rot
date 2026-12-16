package dev.rushorrot.fortress;

import dev.rushorrot.core.round.FortressReveal;
import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.StructurePlace;
import dev.rushorrot.notice.Notices;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;

/**
 * What players are told of 下界要塞的发现与公布 (docs/plan/命运图腾与下界要塞.md §3), all from committed transitions: the
 * discoverer's line, the 要塞指针's own line for everyone else who walks into a fortress, and the broadcast of each reveal.
 *
 * <p>A human walking into a fortress makes two reports ({@code StrongholdCompass.check}): the round's discovery, then the
 * 要塞指针's record among their deeds, queued in that order so they commit in that order. Whether the reporter became the
 * discoverer is known only once the discovery commits, so neither line is said when the reports are queued: the
 * discovery's commit tells its discoverer ({@link #discovered}) and the deed's commit tells everyone else
 * {@link #FOUND}, the same line the 要塞指针 always said. A discoverer whose deed is still to commit is remembered here, so
 * that deed says nothing: one line per entry, never both, never none. A reporter whose deed does not change (the same
 * fortress recorded last) and who discovers nothing is told nothing, as before.
 */
public final class FortressDiscoveries {
    /** The 要塞指针's line for a fortress recorded among the deeds. */
    public static final String FOUND = "已记下这座下界要塞的位置";

    private record Key(UUID player, StructurePlace place) {}

    private static final class State {
        UUID round;
        /** Player → the deed's place → the fortress it is in, for each entry reported in {@link #round}. */
        final Map<UUID, Map<StructurePlace, NetherFortresses.Start>> reported = new HashMap<>();
        /** Discoverers told already, by the deed still to commit for the same entry. */
        final Set<Key> told = new HashSet<>();

        void round(UUID id) {
            if (id.equals(round)) return;
            round = id;
            reported.clear();
            told.clear();
        }
    }

    private static final Map<MinecraftServer, State> STATES = new WeakHashMap<>();

    private FortressDiscoveries() {}

    /** Drops everything remembered for {@code server}. */
    public static void close(MinecraftServer server) { STATES.remove(server); }

    /**
     * Server thread, before either report of an entry is made: {@code player} of {@code roundId} stands in the fortress
     * started in {@code start}, and their deeds are about to record {@code place} for it.
     */
    public static void reported(MinecraftServer server, UUID roundId, UUID player, NetherFortresses.Start start, StructurePlace place) {
        var state = STATES.computeIfAbsent(server, s -> new State());
        state.round(roundId);
        state.reported.computeIfAbsent(player, p -> new HashMap<>()).put(place, start);
    }

    /**
     * After every commit, {@code before} to {@code after}: tells each new discoverer ({@link #discovered}), each other
     * human whose deeds now hold another fortress {@link #FOUND}, and every online player each fortress revealed
     * ({@link #revealed}).
     */
    public static void committed(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        var state = STATES.computeIfAbsent(server, s -> new State());
        state.round(after.roundId());
        if (!before.roundId().equals(after.roundId())) return;
        var earlier = before.commons().netherFortresses().fortresses();
        after.commons().netherFortresses().fortresses().forEach((start, fortress) -> {
            if (earlier.containsKey(start)) return;
            // New in this commit: only a discovery adds a fortress, and only its discoverer's report makes one.
            var discoverer = fortress.discoverer();
            var player = server.getPlayerList().getPlayer(discoverer);
            if (player != null) Notices.hint(player, discovered(FortressReveal.revealSeconds(after.rules())));
            var life = after.participants().get(discoverer);
            var recorded = life == null ? Optional.<StructurePlace>empty() : life.deeds().fortressReached();
            state.reported.getOrDefault(discoverer, Map.of()).forEach((place, at) -> {
                if (at.equals(start) && !recorded.equals(Optional.of(place))) state.told.add(new Key(discoverer, place));
            });
        });
        for (var life : after.participants().values()) {
            var previous = before.participants().get(life.id());
            var place = life.deeds().fortressReached();
            if (previous == null || place.isEmpty() || previous.deeds().fortressReached().equals(place)) continue;
            var places = state.reported.get(life.id());
            if (places != null) places.remove(place.get());
            boolean told = state.told.remove(new Key(life.id(), place.get()));
            // Any other deed this player still owed is moot now: a later entry records its fortress afresh.
            state.told.removeIf(key -> key.player().equals(life.id()));
            if (told) continue;
            var player = server.getPlayerList().getPlayer(life.id());
            if (player != null) Notices.hint(player, FOUND);
        }
        for (var reveal : FortressReveal.newlyRevealed(before, after)) {
            var discoverer = after.participants().get(reveal.discoverer());
            Notices.broadcast(server, revealed(discoverer == null ? "" : discoverer.name()));
        }
    }

    /** The discoverer's line: the fortress is recorded and, {@code seconds} of challenge time later, revealed to the humans. */
    public static String discovered(long seconds) {
        return "已记下这座下界要塞 · " + Notices.key(duration(seconds)) + "后向人类公布";
    }

    /** Everybody's line as the fortress {@code discoverer} found is revealed. */
    public static String revealed(String discoverer) {
        return Notices.name(discoverer) + " 发现的下界要塞已公布 · 人类可在下界的定位栏查看";
    }

    /** {@code seconds} as players read a delay: whole minutes as "N 分钟", anything else as "N 秒". */
    public static String duration(long seconds) {
        return seconds > 0 && seconds % 60 == 0 ? seconds / 60 + " 分钟" : seconds + " 秒";
    }
}
