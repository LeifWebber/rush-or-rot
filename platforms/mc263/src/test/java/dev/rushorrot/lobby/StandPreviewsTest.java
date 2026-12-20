package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The person stand previews' logic that needs no server (design 自定义假人 6): the skin a preview wears without asking
 * anybody, and the profile it is sent, as the camp's statue would have them. The book in its hand needs item components
 * bound by a server's data: {@code WorkshopPreviewSteps} checks it.
 */
class StandPreviewsTest {
    private static final PlayerSkin LOGIN = new PlayerSkin("login", "l"), RECORDED = new PlayerSkin("recorded", null);
    private static final Point AT = new Point(-10.5, 64, 10.5, 90);

    @Test void theSkinIsTheLoginsThenTheRecordedThenTheNameThenTheDefault() {
        var leaf = new Credit("小叶", "Leaf", null, RECORDED);
        assertEquals(new PersonSkins.Shown.Skin(LOGIN), StandPreviews.skin(leaf, LOGIN), "online here: the skin they logged in with");
        assertEquals(new PersonSkins.Shown.Skin(RECORDED), StandPreviews.skin(leaf, null), "offline: the one the credits recorded");
        assertEquals(new PersonSkins.Shown.ByName("Leaf"), StandPreviews.skin(new Credit("小叶", "Leaf", null, null), null),
                "nothing recorded: the client resolves the name at once, nothing is waited for");
        assertEquals(PersonSkins.DEFAULT, StandPreviews.skin(new Credit("小叶", null, null, null), null), "a nickname only: the default skin");
        assertEquals(PersonSkins.DEFAULT, StandPreviews.skin(Figure.NOBODY, null), "nobody: the default skin");
        var unsendable = new PlayerSkin("long", "x".repeat(2000));
        assertEquals(new PersonSkins.Shown.Skin(RECORDED), StandPreviews.skin(leaf, unsendable), "a login skin no client can be sent counts as none");
    }

    @Test void theProfileIsTheCamps() {
        var id = UUID.randomUUID();
        assertEquals(id, PersonSkins.shownId(new Credit("小叶", "Leaf", id, null), AT), "the person's own UUID when stored");
        var named = PersonSkins.shownId(new Credit("小叶", "Leaf", null, null), AT);
        assertEquals(named, PersonSkins.shownId(new Credit("小叶", "Other", null, null), new Point(0, 0, 0, 0)), "else derived from the name, wherever it stands");
        assertNotEquals(PersonSkins.shownId(Figure.NOBODY, AT), PersonSkins.shownId(Figure.NOBODY, new Point(0, 0, 0, 0)),
                "nobody's from where they stand");
        assertEquals("Leaf", PersonSkins.profileName(new Credit("小叶", "Leaf", null, null)));
        assertEquals("小叶", PersonSkins.profileName(new Credit("小叶", null, null, null)));
    }
}
