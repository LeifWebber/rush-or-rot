package dev.rushorrot.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.workshop.DraftCredits;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.player.ProfileLookup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A publish finds its credits and its custom figures in one batch (design 作者展位 2.3, 自定义假人 3). */
class PublishIdentitiesTest {
    private static final Point A = new Point(0.5, 64, 0.5, 0), B = new Point(2.5, 64, 0.5, 0), C = new Point(4.5, 64, 0.5, 0);
    private static final UUID BUILDER = new UUID(4, 1), FRIEND = new UUID(4, 2), KNOWN = new UUID(4, 3);
    private static final PlayerSkin BUILDER_SKIN = new PlayerSkin("builder", "sig"), FRIEND_SKIN = new PlayerSkin("friend", "sig"),
            KNOWN_SKIN = new PlayerSkin("known", "sig");
    private static final List<DraftCredits.Contributor> PARTICIPANTS = List.of(new DraftCredits.Contributor(BUILDER, "Builder", BUILDER_SKIN));

    private static Figure figure(Point at, String account, UUID id) { return new Figure(at, new Credit("", account, id, null), ""); }

    @Test void everybodyIsAskedOnceWhateverNamesThem() {
        var credits = new PackCredits(List.of(new Credit("朋友", "Friend", null, null)), List.of(new Credit("Builder", "Builder", null, null)));
        var figures = List.of(figure(A, "friend", null), figure(B, "builder", null), figure(C, "Known", KNOWN), figure(new Point(6.5, 64, .5, 0), "Known", KNOWN));
        var found = PublishIdentities.of(credits, figures, PARTICIPANTS);
        assertEquals(List.of("Friend"), found.names(), "the participant is found at once; a credit and a figure of one name ask once");
        assertEquals(List.of(KNOWN), found.ids(), "a figure its marker already identified is asked for its skin, once");
        assertEquals(new Credit("", "builder", BUILDER, BUILDER_SKIN), found.figures().get(1).who(), "a participant brings their skin");
    }

    @Test void whatTheBatchFoundIsWrittenAndWhoWasNotIsListed() {
        var credits = new PackCredits(List.of(new Credit("朋友", "Friend", null, null)), List.of(new Credit("阿明", "AMing2024", null, null)));
        var figures = List.of(figure(A, "friend", null), figure(B, "Known", KNOWN), new Figure(C, new Credit("小叶", "Nobody1", null, null), ""),
                new Figure(new Point(6.5, 64, .5, 0), new Credit("村长", null, null, null), ""));
        var answers = new ProfileLookup.Answers(Map.of("friend", new ProfileLookup.Found(FRIEND, FRIEND_SKIN)),
                Map.of(KNOWN, new ProfileLookup.Found(KNOWN, KNOWN_SKIN)));
        var published = PublishIdentities.of(credits, figures, PARTICIPANTS).identified(answers);
        assertEquals(new Credit("朋友", "Friend", FRIEND, FRIEND_SKIN), published.credits().authors().getFirst());
        assertEquals(new Credit("", "friend", FRIEND, FRIEND_SKIN), published.figures().get(0).who(), "found by name: the UUID goes into the pack too");
        assertEquals(new Credit("", "Known", KNOWN, KNOWN_SKIN), published.figures().get(1).who(), "found by UUID: its skin now");
        assertEquals(List.of("阿明（@AMing2024）", "假人 小叶（@Nobody1）"), published.unfound(),
                "the figure without a player name chose the default skin and is not listed");
    }

    @Test void aMarkerRemembersThePlayerItsSpotWasPublishedAs() {
        var mojang = new UUID(0x4000L, 0x8000000000000002L);
        var offline = UUID.nameUUIDFromBytes("OfflinePlayer:Friend".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var figures = List.of(figure(A, "Friend", mojang), figure(B, "Builder", offline), figure(C, "Other", null));
        // A pack's points went through doubles: a hair off is still the spot.
        assertEquals(mojang, PublishIdentities.foundAt(figures, new Point(0.5 + 1e-9, 64, 0.5, 360), "friend"), "the name in any case, a full turn on");
        assertNull(PublishIdentities.foundAt(figures, new Point(0.5, 64, 0.5, 90), "Friend"), "the same spot facing another way is another figure");
        assertNull(PublishIdentities.foundAt(figures, A, "Someone"), "a marker naming somebody else since");
        assertNull(PublishIdentities.foundAt(figures, new Point(1.5, 64, 0.5, 0), "Friend"), "another spot");
        assertNull(PublishIdentities.foundAt(figures, B, "Builder"), "an offline server's UUID says nothing elsewhere");
        assertNull(PublishIdentities.foundAt(figures, C, "Other"), "nobody found");
        assertNull(PublishIdentities.foundAt(figures, A, null));
    }

    @Test void twoFiguresOnOneSpotFacingDifferentWaysEachKeepTheirOwnPlayer() {
        var alice = new UUID(0x4000L, 0x8000000000000003L);
        var bob = new UUID(0x4000L, 0x8000000000000004L);
        var turned = new Point(0.5, 64, 0.5, 90);
        var figures = List.of(figure(A, "Alice", alice), figure(turned, "Bob", bob));
        assertEquals(alice, PublishIdentities.foundAt(figures, A, "Alice"));
        assertEquals(bob, PublishIdentities.foundAt(figures, turned, "Bob"), "the first on the spot naming somebody else does not end the search");
        assertNull(PublishIdentities.foundAt(figures, A, "Bob"));
    }

    @Test void onlyAPlayerFoundAtThisPublishIsWrittenBackToItsMarker() {
        var scanned = List.of(figure(A, "friend", null), figure(B, "Known", KNOWN), figure(C, "Nobody1", null));
        var answers = new ProfileLookup.Answers(Map.of("friend", new ProfileLookup.Found(FRIEND, FRIEND_SKIN)),
                Map.of(KNOWN, new ProfileLookup.Found(KNOWN, KNOWN_SKIN)));
        var published = PublishIdentities.of(new PackCredits(List.of(), List.of()), scanned, PARTICIPANTS).identified(answers).figures();
        // The marker that already knew its player is not told again: its builder may have renamed it meanwhile.
        assertEquals(List.of(published.get(0)), PublishIdentities.foundSince(scanned, published));
        assertEquals(List.of(), PublishIdentities.foundSince(List.of(), published), "nothing scanned, nothing to write");
    }

    @Test void aBatchAsksEachNameAndUuidOnceWithinOneTimeLimit() throws Exception {
        var asked = Collections.synchronizedList(new ArrayList<String>());
        var lookup = ProfileLookup.using(new ProfileLookup.Resolver(
                name -> { asked.add(name); return name.equalsIgnoreCase("friend") ? Optional.of(new ProfileLookup.Found(FRIEND, FRIEND_SKIN)) : Optional.empty(); },
                id -> { asked.add(id.toString()); return Optional.of(new ProfileLookup.Found(id, KNOWN_SKIN)); }));
        var answers = lookup.find(List.of("Friend", "friend", "Ghost"), List.of(KNOWN, KNOWN)).get(10, TimeUnit.SECONDS);
        assertEquals(List.of("Friend", "Ghost", KNOWN.toString()), asked, "names regardless of case, then UUIDs, each once");
        assertEquals(new ProfileLookup.Found(FRIEND, FRIEND_SKIN), answers.named("FRIEND"));
        assertNull(answers.named("Ghost"));
        assertEquals(KNOWN_SKIN, answers.byId().get(KNOWN).skin());
        assertTrue(lookup.identifies());
        var offline = ProfileLookup.using(ProfileLookup.Resolver.NOBODY);
        assertFalse(offline.identifies(), "an offline server vouches for nobody");
        assertEquals(ProfileLookup.Answers.NONE, offline.find(List.of("Friend"), List.of(KNOWN)).get(1, TimeUnit.SECONDS), "…and asks nobody");
    }
}
