package dev.rushorrot.record;

import dev.rushorrot.dialog.DialogClicks;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.common.ClientboundClearDialogPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The camp's record desk (战绩台, the {@code history} facility): native dialogs any verified camp body opens with a
 * right click, a monster waiting in the courtyard included. No page is kept per player: every click is a request that
 * is checked again ({@link LobbyRuntime#recordDesk}) and answered from a fresh query, so a page always shows the records
 * as they are now. Pages are built by {@link RecordDeskPages}.
 *
 * <p>Each connection has at most one desk request in flight (a query, or a book claim with the card it may reopen);
 * clicks arriving meanwhile are dropped, since that answer replaces the page anyway. One player therefore holds at
 * most one of the session's bounded query slots, however fast their client sends.
 *
 * <p>Click paths under {@code rush_or_rot:records/}: {@code front}, {@code board/<page>}, {@code rounds/<page>},
 * {@code card/<round>/<from>}, {@code roster/<round>/<from>/<page>}, {@code book/<round>/<from>},
 * {@code career/<player>} and {@code close}; {@code from} is the page of rounds the card was opened from. The camp
 * archive (档案区) opens careers and rosters here too ({@link #openCareer}, {@link #openRoster}).
 */
public final class RecordDesk {
    static final String ACTIONS = "records";
    private static final int MAX_PAGE = 10_000;
    /** A request whose answer never came (a session closed under it) stops blocking the player after this long. */
    private static final long STALE_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final Logger LOGGER = LoggerFactory.getLogger("ror-records");
    /** The request in flight per player, server thread only. */
    private static final Map<UUID, Request> IN_FLIGHT = new HashMap<>();

    private record Request(Object connection, long since) {}

    // Clicks only ever answer a page this class has shown, so registering on first use is early enough.
    static { DialogClicks.register(ACTIONS, RecordDesk::clicked); }

    private RecordDesk() {}

    /** Right-clicking the desk: its first screen. False when this player cannot use the desk now. */
    public static boolean open(ServerPlayer player) {
        var session = LobbyRuntime.recordDesk(player).orElse(null);
        if (session == null) return false;
        var request = begin(player);
        if (request != null) front(player, session, request);
        return true;
    }

    /**
     * {@code subject}'s career, shown to {@code viewer}: any player, online or not, with or without settled rounds.
     * False when the viewer cannot use the desk now.
     */
    public static boolean openCareer(ServerPlayer viewer, UUID subject) {
        var session = LobbyRuntime.recordDesk(viewer).orElse(null);
        if (session == null) return false;
        var request = begin(viewer);
        if (request != null) career(viewer, session, subject, request);
        return true;
    }

    /**
     * The score card of {@code round}, shown to {@code viewer}: what right-clicking the camp podium's champion opens.
     * Its way back leads to the first page of rounds. False when the viewer cannot use the desk now.
     */
    public static boolean openCard(ServerPlayer viewer, UUID round) {
        var session = LobbyRuntime.recordDesk(viewer).orElse(null);
        if (session == null) return false;
        var request = begin(viewer);
        if (request != null) card(viewer, session, round, 1, Optional.empty(), request);
        return true;
    }

    /**
     * The first page of {@code round}'s full roster, shown to {@code viewer}: what the camp archive's round list offers
     * for the round on its stands. Its way back leads to that round's card. False when the viewer cannot use the desk now.
     */
    public static boolean openRoster(ServerPlayer viewer, UUID round) {
        var session = LobbyRuntime.recordDesk(viewer).orElse(null);
        if (session == null) return false;
        var request = begin(viewer);
        if (request != null) show(viewer, request, session.records().roster(round, RecordDeskPages.ROSTER_PAGE + 1, 0),
                roster -> roster.map(r -> RecordDeskPages.roster(r.round(), r.participants(), 1, 1))
                        .orElseGet(() -> RecordDeskPages.missingRound(1)));
        return true;
    }

    /** A request still in flight for this body is forgotten; its late answer finds the connection closed. */
    public static void disconnected(ServerPlayer player) {
        var request = IN_FLIGHT.get(player.getUUID());
        if (request != null && request.connection() == player.connection) IN_FLIGHT.remove(player.getUUID());
    }

    private static void clicked(ServerPlayer player, String action) {
        var session = LobbyRuntime.recordDesk(player).orElse(null);
        // Left the camp (or the records closed) since the page was shown: the page goes too.
        if (session == null || action.equals("close")) { clear(player); return; }
        var part = action.split("/", -1);
        try { validate(part); }
        catch (IllegalArgumentException forged) {
            // Only a forged or stale path gets here; the client still waits for an answer.
            clear(player);
            return;
        }
        var request = begin(player);
        if (request == null) return;
        switch (part[0]) {
            case "front" -> front(player, session, request);
            case "board" -> {
                int page = page(part[1]);
                show(player, request, session.records().leaderboard(RecordDeskPages.BOARD_PAGE + 1, (page - 1) * RecordDeskPages.BOARD_PAGE),
                        rows -> RecordDeskPages.board(rows, page));
            }
            case "rounds" -> {
                int page = page(part[1]);
                show(player, request, session.records().roundListings(RecordDeskPages.ROUNDS_PAGE + 1, (page - 1) * RecordDeskPages.ROUNDS_PAGE),
                        rows -> RecordDeskPages.rounds(rows, page));
            }
            case "card" -> card(player, session, UUID.fromString(part[1]), page(part[2]), Optional.empty(), request);
            case "roster" -> {
                int from = page(part[2]), page = page(part[3]);
                show(player, request, session.records().roster(UUID.fromString(part[1]), RecordDeskPages.ROSTER_PAGE + 1, (page - 1) * RecordDeskPages.ROSTER_PAGE),
                        roster -> roster.map(r -> RecordDeskPages.roster(r.round(), r.participants(), page, from))
                                .orElseGet(() -> RecordDeskPages.missingRound(from)));
            }
            case "book" -> book(player, UUID.fromString(part[1]), page(part[2]), request);
            case "career" -> career(player, session, UUID.fromString(part[1]), request);
            default -> throw new IllegalStateException("Validated above");
        }
    }

    private static void front(ServerPlayer player, RoundSession session, Request request) {
        show(player, request, session.records().honours(RecordDeskPages.FRONT_FASTEST),
                honours -> RecordDeskPages.front(honours.champion(), honours.fastest(), player.getUUID()));
    }

    private static void card(ServerPlayer player, RoundSession session, UUID round, int from, Optional<String> notice, Request request) {
        show(player, request, session.records().roundCard(round), card -> card.map(c -> RecordDeskPages.card(c, from, notice))
                .orElseGet(() -> RecordDeskPages.missingRound(from)));
    }

    private static void career(ServerPlayer player, RoundSession session, UUID subject, Request request) {
        var online = player.level().getServer().getPlayerList().getPlayer(subject);
        String fallback = online == null ? null : online.getGameProfile().name();
        show(player, request, session.records().seasonCareer(subject), career ->
                RecordDeskPages.career(subject, career.career(), fallback, subject.equals(player.getUUID()), career.season()));
    }

    /**
     * The card's book button: a copy of that round's report. A book in the inventory closes the desk so the line saying
     * so is seen; a refusal reopens the card, saying why at its top. The claim and that reopening count as one request.
     */
    private static void book(ServerPlayer player, UUID round, int from, Request request) {
        RoundRuntime.manualBook(player, round, refusal -> {
            var session = LobbyRuntime.recordDesk(player).orElse(null);
            if (refusal.isEmpty()) {
                end(player, request);
                clear(player);
                Notices.hint(player, "这一轮的 " + Notices.key("战报") + " 放进了你的背包");
            } else if (session == null) {
                end(player, request);
                clear(player);
                Notices.refuse(player, refusal.get());
            } else {
                Notices.refuse(player, refusal.get());
                card(player, session, round, from, refusal, request);
            }
        });
    }

    /** Answers a request once its query is back, unless the player has left the desk meanwhile. */
    private static <T> void show(ServerPlayer player, Request request, CompletableFuture<T> query, Function<T, ? extends Dialog> page) {
        query.whenComplete((value, error) -> {
            end(player, request);
            if (!player.connection.isAcceptingMessages()
                    || player.level().getServer().getPlayerList().getPlayer(player.getUUID()) != player) return;
            if (LobbyRuntime.recordDesk(player).isEmpty()) { clear(player); return; }
            Dialog dialog;
            if (error != null) {
                LOGGER.debug("Record desk query for {} failed", player.getUUID(), error);
                dialog = RecordDeskPages.unavailable();
            } else {
                try { dialog = page.apply(value); }
                catch (RuntimeException unreadable) {
                    LOGGER.warn("Record desk page for {} could not be built", player.getUUID(), unreadable);
                    dialog = RecordDeskPages.unavailable();
                }
            }
            player.connection.send(new ClientboundShowDialogPacket(Holder.direct(dialog)));
        });
    }

    /** Takes this player's one request slot; null while an earlier request of this connection is still in flight. */
    private static Request begin(ServerPlayer player) {
        long now = System.nanoTime();
        var current = IN_FLIGHT.get(player.getUUID());
        if (current != null && current.connection() == player.connection && now - current.since() < STALE_NANOS) return null;
        var request = new Request(player.connection, now);
        IN_FLIGHT.put(player.getUUID(), request);
        return request;
    }

    private static void end(ServerPlayer player, Request request) {
        IN_FLIGHT.remove(player.getUUID(), request);
    }

    private static void clear(ServerPlayer player) {
        player.connection.send(ClientboundClearDialogPacket.INSTANCE);
    }

    /** Throws unless {@code part} is one of the paths the pages send, with every value in range. */
    private static void validate(String[] part) {
        switch (part[0]) {
            case "front" -> expect(part, 1);
            case "board", "rounds" -> { expect(part, 2); page(part[1]); }
            case "card" -> { expect(part, 3); UUID.fromString(part[1]); page(part[2]); }
            case "roster" -> { expect(part, 4); UUID.fromString(part[1]); page(part[2]); page(part[3]); }
            case "book" -> { expect(part, 3); UUID.fromString(part[1]); page(part[2]); }
            case "career" -> { expect(part, 2); UUID.fromString(part[1]); }
            default -> throw new IllegalArgumentException("Unknown desk action");
        }
    }

    private static void expect(String[] part, int length) {
        if (part.length != length) throw new IllegalArgumentException("Malformed desk action");
    }

    private static int page(String text) {
        int page = Integer.parseInt(text);
        if (page < 1 || page > MAX_PAGE) throw new IllegalArgumentException("Page out of range");
        return page;
    }

}
