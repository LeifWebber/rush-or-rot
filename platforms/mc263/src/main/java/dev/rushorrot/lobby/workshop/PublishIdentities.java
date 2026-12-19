package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.workshop.DraftCredits;
import dev.rushorrot.player.ProfileLookup;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Whom a publish looks up, and what it writes once the answers are in (design 作者展位 2.3, 自定义假人 3): the credits
 * and the custom figures alike, in one batch. Both are first found among the draft's participants, who bring their
 * latest skin; a credit left without a UUID is then asked for by player name; a figure the same way, or, when its
 * marker already knows the player (an online server found them as the builder saved it), by that UUID for the skin
 * now. Everybody is asked once, however many credits and figures name them. Pure, so a test can check the batch.
 *
 * @param credits the credits with the participants found in them
 * @param figures the figures with the participants found in them
 */
record PublishIdentities(PackCredits credits, List<Figure> figures) {
    /**
     * Credits and figures found among {@code participants}. A figure's participant counts on any server, as a
     * credit's does: the camp tells an offline server's UUIDs from Mojang's ({@code PersonSkins.Key}).
     */
    static PublishIdentities of(PackCredits credits, List<Figure> figures, List<DraftCredits.Contributor> participants) {
        var found = figures.stream().map(f -> f.withWho(DraftCredits.matchParticipant(f.who(), participants))).toList();
        return new PublishIdentities(DraftCredits.matchParticipants(credits, participants), found);
    }

    /** The player names to ask about: every credit and figure without a UUID that has one, each once regardless of case. */
    List<String> names() {
        var out = new ArrayList<String>();
        for (var credit : credits.all()) if (asksByName(credit)) out.add(credit.account());
        for (var figure : figures) if (asksByName(figure.who())) out.add(figure.who().account());
        var seen = new java.util.HashSet<String>();
        return out.stream().filter(a -> seen.add(a.toLowerCase(java.util.Locale.ROOT))).toList();
    }

    /** The UUIDs to ask about for a skin: figures whose marker knows the player but whose skin no participant brought. */
    List<UUID> ids() {
        return figures.stream().map(Figure::who).filter(w -> w.id() != null && w.skin() == null).map(Credit::id).distinct().toList();
    }

    private static boolean asksByName(Credit who) { return who.id() == null && Credit.isPlayerName(who.account()); }

    /**
     * The credits and figures to publish with what {@code answers} found: a name found becomes that player with their
     * skin (a credit settled as {@link DraftCredits#published} settles it), a UUID asked about takes its skin now. A
     * figure whose UUID was not answered keeps it, without a skin: the camp asks again.
     */
    PublishIdentities identified(ProfileLookup.Answers answers) {
        var authors = credits.authors().stream().map(c -> identify(c, answers)).toList();
        var coauthors = credits.coauthors().stream().map(c -> identify(c, answers)).toList();
        var found = figures.stream().map(f -> f.withWho(identify(f.who(), answers))).toList();
        return new PublishIdentities(DraftCredits.published(new PackCredits(authors, coauthors)), found);
    }

    private static Credit identify(Credit who, ProfileLookup.Answers answers) {
        if (who.id() != null) {
            var now = who.skin() == null ? answers.byId().get(who.id()) : null;
            return now == null || now.skin() == null ? who : who.withIdentity(who.id(), now.skin());
        }
        var player = who.account() == null ? null : answers.named(who.account());
        return player == null ? who : who.withIdentity(player.id(), player.skin() != null ? player.skin() : who.skin());
    }

    /**
     * Who the publish could not find, as {@code 阿明（@AMing2024）} for a credit and {@code 假人 小叶（@Leaf）} for a
     * figure: they show the default skin. A figure given no player name chose that and is not listed.
     */
    List<String> unfound() {
        var out = new ArrayList<String>();
        for (var c : credits.all()) if (c.id() == null) out.add(c.account() == null ? c.name() : c.name() + "（@" + c.account() + "）");
        for (var f : figures) {
            var who = f.who();
            if (who.id() != null || who.skin() != null || who.account() == null) continue;
            out.add("假人 " + (who.name().isEmpty() ? "@" + who.account() : who.name() + "（@" + who.account() + "）"));
        }
        return List.copyOf(out);
    }

    /**
     * Those of {@code published} that the publish found a player for when {@code scanned}, the same figures as their
     * markers had them, knew none: the only ones to write back to the draft's markers. A marker that knew its player
     * when it was scanned is not told again, so one whose builder gave it another name while the publish ran, which
     * forgets the player, is not handed the old one back.
     */
    static List<Figure> foundSince(List<Figure> scanned, List<Figure> published) {
        var out = new ArrayList<Figure>();
        for (int i = 0; i < Math.min(scanned.size(), published.size()); i++)
            if (scanned.get(i).who().id() == null && published.get(i).who().id() != null) out.add(published.get(i));
        return List.copyOf(out);
    }

    /** How far apart a marker and a figure's point may be and still be one spot: a pack's points went through doubles. */
    private static final double SAME_SPOT = 1e-3;
    /** The same for the way they face, in degrees: a pack's facings went through text. */
    private static final double SAME_FACING = 1e-2;

    /**
     * The player that one of {@code figures} on {@code at}, facing the same way, was published as, for the marker
     * standing there that names {@code account} (in any case) but no player yet; null when none fits. The facing is
     * part of the point, as it is in the plan: two figures may share a spot facing different ways, each with its own
     * player. Only a Mojang UUID is one to remember: an offline server's says nothing on another server ({@link
     * ProfileLookup#isMojangId}). This is how a figure found only at publish follows that player afterwards (design
     * 自定义假人 3) — written back to the draft's marker, and onto the markers of a draft made from the pack.
     */
    static UUID foundAt(List<Figure> figures, Point at, String account) {
        if (account == null) return null;
        for (var figure : figures) {
            var p = figure.point();
            if (Math.abs(p.x() - at.x()) > SAME_SPOT || Math.abs(p.y() - at.y()) > SAME_SPOT || Math.abs(p.z() - at.z()) > SAME_SPOT) continue;
            if (Math.abs(Math.IEEEremainder(p.yaw() - at.yaw(), 360)) > SAME_FACING) continue;
            var who = figure.who();
            if (account.equalsIgnoreCase(who.account()) && ProfileLookup.isMojangId(who.id())) return who.id();
        }
        return null;
    }
}
