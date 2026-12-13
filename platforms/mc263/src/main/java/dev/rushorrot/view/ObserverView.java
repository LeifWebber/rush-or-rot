package dev.rushorrot.view;

import dev.rushorrot.disguise.MonsterDisguise;
import dev.rushorrot.lobby.CampHeads;
import dev.rushorrot.lobby.CampHonourDisplay;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.PacketBooth;
import dev.rushorrot.monster.MonsterBowDisplay;
import dev.rushorrot.monster.MonsterBowGauge;
import dev.rushorrot.record.TabListRuntime;
import dev.rushorrot.revival.TotemDrops;
import dev.rushorrot.revival.TotemTab;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

/**
 * What one player's client is shown of the shared world, packet by packet: monster disguises, camp monsters' role
 * heads, the owner's own bow presentation (its dressing and the experience bar it borrows) and the camp's honours. Every packet a game connection sends passes here
 * ({@code DisguiseConnectionMixin}), and so does every packet recorded into that player's server-side replay
 * ({@code dev.rushorrot.replay.ReplayCompat}), so footage shows what the player saw, also where the recorder builds
 * packets of its own (snapshots) that never reach the connection.
 *
 * <p>A function of the observer and the packet alone: it never mutates the packet, never sends anything and keeps no
 * record of what it returned, so a caller may apply it to a packet that has passed here already and get an equivalent
 * packet back (a live packet is rewritten when sent and again when the replay records it). Bookkeeping about what a
 * client has actually received belongs on the sending path, not here.
 */
public final class ObserverView {
    private ObserverView() {}

    /** Any thread, as packets are sent from any thread; off the server thread each step relies only on what it publishes. */
    public static Packet<?> rewrite(ServerPlayer observer, Packet<?> packet) {
        // Observer appearance first (a disguise, or a camp monster's role head), then the owner's private bow
        // presentation, then the camp's honours (which leave a disguised body's packets alone: a disguise is never outlined).
        var dressed = CampHeads.rewrite(observer, MonsterDisguise.rewrite(observer, packet));
        var disguised = MonsterBowGauge.rewrite(observer, MonsterBowDisplay.rewrite(observer, dressed));
        return CampHonourDisplay.rewrite(observer, disguised);
    }

    /**
     * One part of what {@code observer}'s client is shown beyond any packet of the shared world, as packets that tell a
     * client that has only the server's own state the same. {@code subject} names it for a log line.
     */
    public record Restatement(String subject, Function<ServerPlayer, List<Packet<?>>> packets) {}

    private static final List<Restatement> RESTATEMENTS = Stream.of(
            Stream.of(new Restatement("地上图腾的发光队伍", TotemDrops::restatement),
                    new Restatement("营地庭院的角色模型", observer -> camp(observer, camp -> camp.roleModels().restatement(observer)))),
            // Every packet-only booth of the camp, each a part of its own: a kind added there is restated here too.
            Arrays.stream(PacketBooth.Kind.values()).map(kind ->
                    new Restatement(kind.subject(), observer -> camp(observer, camp -> camp.booth(kind).restatement(observer)))),
            Stream.of(new Restatement("追猎展示页", observer -> camp(observer, camp -> camp.projections().restatement(observer))),
                    new Restatement("标签页的复生次数", TotemTab::restatement),
                    new Restatement("标签页页眉页脚", TabListRuntime::restatement),
                    // Last, so they also win over any team the snapshot put the same names in.
                    new Restatement("营地荣誉队伍", CampHonourDisplay::restatement)))
            .flatMap(part -> part).toList();

    /**
     * Everything {@code observer}'s client is shown beyond any packet of the shared world, part by part, each read on
     * its own ({@link Restatement#packets}): the floor totems' glow team; the camp's courtyard models, podium, archive
     * statues, credit stands and hunt display (entities, and their teams, that exist in packets only); the revival charges in the
     * player list and its header and footer; and the camp's honour teams. A server-side replay's snapshot rebuilds a
     * client from the server's state alone, each packet passed through {@link #rewrite}, and adds these after it.
     * Each part stands alone: the entities have IDs of their own, which no shared entity has, and the teams and the
     * objective names no other team or objective uses, so the order only keeps each part's own (its entities before
     * its team, as sent live), and one part failing leaves the others whole. Read them on the server thread; reading
     * only reads, and sends nothing.
     *
     * <p>What is not here and why: the tracking compass's needle and the vaults' per-player states are sent again every
     * second while they last, so a replay shows them again within a second of a chunk's start (a jump replays the
     * chunk from its snapshot up to the chosen moment); the locator bar's waypoints and a spectator's camera are never
     * recorded at all (Arcade Replay drops those packets).
     */
    public static List<Restatement> restatements() { return RESTATEMENTS; }

    private static List<Packet<?>> camp(ServerPlayer observer, Function<LobbyInteractions, List<Packet<?>>> part) {
        return LobbyInteractions.get(observer.level().getServer()).map(part).orElse(List.of());
    }
}
