package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.UUID;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * The person stands' logic that needs no server (design 自定义假人 2): which skin a statue wears, how far a head turns
 * on its own, the pretend health and its totem, what a blow takes off, and what an author's book is cut to.
 */
class PersonBoothsTest {
    private static final PlayerSkin SEEN = new PlayerSkin("seen", "s"), FETCHED = new PlayerSkin("fetched", "f"),
            RECORDED = new PlayerSkin("recorded", null);

    // ---- Skins ---------------------------------------------------------------------------------------------------

    private static PersonSkins.Dated at(PlayerSkin skin, int tick) { return new PersonSkins.Dated(skin, tick); }

    @Test void whileOnlineTheLoginSkinWins() {
        assertEquals(new PersonSkins.Shown.Skin(SEEN), PersonSkins.choose(at(SEEN, 10), true, at(FETCHED, 20), RECORDED, "Leaf", true),
                "online now: the skin they logged in with, even under a newer lookup");
    }

    @Test void offlineTheNewerOfLoginAndLookupWins() {
        assertEquals(new PersonSkins.Shown.Skin(FETCHED), PersonSkins.choose(at(SEEN, 10), false, at(FETCHED, 20), RECORDED, "Leaf", true),
                "changed while away: the lookup since the last login");
        assertEquals(new PersonSkins.Shown.Skin(SEEN), PersonSkins.choose(at(SEEN, 30), false, at(FETCHED, 20), RECORDED, "Leaf", true),
                "logged in since the last lookup: that login's skin");
        assertEquals(new PersonSkins.Shown.Skin(SEEN), PersonSkins.choose(at(SEEN, 20), false, at(FETCHED, 20), RECORDED, "Leaf", true),
                "the same tick: the login's");
        assertEquals(new PersonSkins.Shown.Skin(FETCHED), PersonSkins.choose(null, false, at(FETCHED, 20), RECORDED, "Leaf", false), "never seen: looked up");
        assertEquals(new PersonSkins.Shown.Skin(SEEN), PersonSkins.choose(at(SEEN, 5), false, null, RECORDED, "Leaf", true), "never found: seen");
    }

    @Test void thenThePacksThenTheNameThenTheDefault() {
        assertEquals(new PersonSkins.Shown.Skin(RECORDED), PersonSkins.choose(null, false, null, RECORDED, "Leaf", true), "the pack's");
        assertEquals(new PersonSkins.Shown.ByName("Leaf"), PersonSkins.choose(null, false, null, null, "Leaf", true), "then the client resolves the name");
        assertEquals(PersonSkins.DEFAULT, PersonSkins.choose(null, false, null, null, null, true), "nobody: the default skin");
        assertEquals(PersonSkins.DEFAULT, PersonSkins.choose(null, false, null, null, "小叶", true), "no name a Mojang account could have");
    }

    @Test void theClientResolvesTheNameOnlyOnceTheServersLookupHasAnswered() {
        assertEquals(PersonSkins.DEFAULT, PersonSkins.choose(null, false, null, null, "Leaf", false), "still asking: the default skin for now");
        assertEquals(new PersonSkins.Shown.ByName("Leaf"), PersonSkins.choose(null, false, null, null, "Leaf", true));
    }

    @Test void aSkinNoClientCouldBeSentCountsAsNone() {
        var unsendable = new PlayerSkin("long", "x".repeat(2000));
        assertEquals(new PersonSkins.Shown.Skin(FETCHED), PersonSkins.choose(at(unsendable, 30), true, at(FETCHED, 20), null, "Leaf", false),
                "online with a skin no client can be sent: the lookup's");
        assertEquals(new PersonSkins.Shown.Skin(SEEN), PersonSkins.choose(at(SEEN, 10), false, at(unsendable, 20), null, "Leaf", false),
                "a newer lookup with such a skin: the login's");
    }

    @Test void whoIsAskedAboutDependsOnTheServersMode() {
        var id = UUID.randomUUID();
        var credited = new Credit("小叶", "Leaf", id, null);
        assertEquals(new PersonSkins.Key(id, null), PersonSkins.Key.of(credited, true), "online: by UUID");
        assertEquals(new PersonSkins.Key(null, "Leaf"), PersonSkins.Key.of(credited, false), "offline: always by name");
        assertEquals(new PersonSkins.Key(null, "Leaf"), PersonSkins.Key.of(new Credit("小叶", "Leaf", null, null), true), "online without a UUID: by name");
        assertNull(PersonSkins.Key.of(new Credit("小叶", null, null, null), true), "nothing to ask by");
        assertNull(PersonSkins.Key.of(new Credit("小叶", "小叶", null, null), false), "no name Mojang could know");
    }

    @Test void onlyAMojangUuidIsAskedAboutByUuid() {
        var offline = UUID.nameUUIDFromBytes("OfflinePlayer:Leaf".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(3, offline.version());
        assertEquals(new PersonSkins.Key(null, "Leaf"), PersonSkins.Key.of(new Credit("小叶", "Leaf", offline, null), true),
                "an offline server's UUID, from a pack published there: by name even online");
        assertNull(PersonSkins.Key.of(new Credit("小叶", null, offline, null), true), "…and without a name nobody is asked");
        var mojang = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        assertEquals(4, mojang.version());
        assertEquals(new PersonSkins.Key(mojang, null), PersonSkins.Key.of(new Credit("3Leaves", "3Leaves", mojang, null), true));
    }

    @Test void onAnOnlineServerOnlyAMojangUuidIsWhoThePersonIs() {
        var offline = UUID.nameUUIDFromBytes("OfflinePlayer:Leaf".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var mojang = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        var fromOffline = new PersonSkins.Identity(new Credit("小叶", "Leaf", offline, null), true);
        assertNull(fromOffline.id(), "a pack published offline: no identity online, recognised by name");
        assertEquals(new PersonSkins.Key(null, "Leaf"), fromOffline.key());
        fromOffline.learn(offline, new PersonLookups());
        assertNull(fromOffline.id(), "a version 3 UUID is never learnt");
        assertEquals(mojang, new PersonSkins.Identity(new Credit("3Leaves", "3Leaves", mojang, null), true).id());
        var offlineServer = new PersonSkins.Identity(new Credit("3Leaves", "3Leaves", mojang, null), false);
        offlineServer.learn(mojang, new PersonLookups());
        assertNull(offlineServer.id(), "an offline server goes by name, whatever UUID it learns");
        assertEquals(new PersonSkins.Key(null, "3Leaves"), offlineServer.key());
    }

    @Test void aUuidFoundByNameIsAskedAboutFromThenOnKeepingWhatWasFound() {
        var mojang = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        var lookups = new PersonLookups();
        var identity = new PersonSkins.Identity(new Credit("小叶", "Leaf", null, null), true);
        var byName = identity.key();
        lookups.put(byName, new dev.rushorrot.player.ProfileLookup.Found(mojang, FETCHED), 40);
        identity.learn(lookups.found(byName).id(), lookups);
        assertEquals(mojang, identity.id());
        var byId = new PersonSkins.Key(mojang, null);
        assertEquals(byId, identity.key(), "asked by the UUID from now on");
        assertTrue(lookups.answered(byId), "already answered: the client is not left waiting again");
        assertEquals(at(FETCHED, 40), lookups.skin(byId), "the skin found by name stays on, dated as it was");
        identity.learn(mojang, lookups);
        assertEquals(byId, identity.key(), "learning it again changes nothing");
    }

    @Test void anAnswerStillOnItsWayWhenThePersonLoggedInIsTheirsToo() {
        var mojang = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        var other = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        var lookups = new PersonLookups();
        var identity = new PersonSkins.Identity(new Credit("小叶", "Leaf", null, null), true);
        var byName = identity.key();
        var byId = new PersonSkins.Key(mojang, null);
        // The login is learnt before the lookup by name answers.
        identity.learn(mojang, lookups);
        assertEquals(byId, identity.key());
        assertFalse(lookups.answered(byId), "nothing was had by name yet");
        lookups.put(byName, new dev.rushorrot.player.ProfileLookup.Found(mojang, FETCHED), 40);
        assertTrue(lookups.answered(byId));
        assertEquals(at(FETCHED, 40), lookups.skin(byId), "the late answer names the same player: theirs");
        // Another stand asked about the same player by UUID a moment earlier: the later had of the two stays.
        lookups.put(byId, new dev.rushorrot.player.ProfileLookup.Found(mojang, SEEN), 30);
        assertEquals(at(FETCHED, 40), lookups.skin(byId), "an older answer does not take a newer one back");
        lookups.put(byId, new dev.rushorrot.player.ProfileLookup.Found(mojang, SEEN), 50);
        assertEquals(at(SEEN, 50), lookups.skin(byId));
        // The name turned out to be somebody else's by the time it answered: not this player's skin.
        lookups.put(byName, new dev.rushorrot.player.ProfileLookup.Found(other, RECORDED), 60);
        assertEquals(at(SEEN, 50), lookups.skin(byId));
    }

    @Test void whatWasFoundByNameForSomebodyElseIsNotAdopted() {
        var mojang = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        var other = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        var lookups = new PersonLookups();
        var byName = new PersonSkins.Key(null, "Leaf");
        var byId = new PersonSkins.Key(mojang, null);
        lookups.put(byName, new dev.rushorrot.player.ProfileLookup.Found(other, FETCHED), 40);
        lookups.adopt(byName, byId);
        assertNull(lookups.skin(byId));
        assertTrue(lookups.answered(byId), "answered all the same: the client is not left waiting");
    }

    // ---- Turning the head alone ----------------------------------------------------------------------------------

    /** A stand facing south (yaw 0) at the origin; a viewer's eyes {@code degrees} round from straight ahead, 4 blocks out. */
    private static Vec3 eyeAt(float degrees) {
        double r = Math.toRadians(degrees);
        return new Vec3(-Math.sin(r) * 4, PersonTurns.EYE, Math.cos(r) * 4);
    }

    private static final Point SOUTH = new Point(0, 0, 0, 0);

    @Test void theHeadFollowsAViewerWithinFiftyDegrees() {
        var gaze = HeadTurns.glance(SOUTH, PersonTurns.EYE, eyeAt(30), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertTrue(gaze.watching());
        assertEquals(30, gaze.yaw(), 1e-3);
        var other = HeadTurns.glance(SOUTH, PersonTurns.EYE, eyeAt(-45), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertEquals(-45, other.yaw(), 1e-3);
    }

    @Test void theHeadTurnsBackBeyondFiftyDegreesAndOutOfRange() {
        var beyond = HeadTurns.glance(SOUTH, PersonTurns.EYE, eyeAt(60), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertFalse(beyond.watching());
        assertEquals(0, beyond.yaw(), 1e-3, "back to the facing, not held at the edge");
        assertEquals(0, beyond.pitch(), 1e-3);
        var behind = HeadTurns.glance(SOUTH, PersonTurns.EYE, eyeAt(170), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertEquals(0, behind.yaw(), 1e-3);
        var far = HeadTurns.glance(SOUTH, PersonTurns.EYE, eyeAt(10).scale(3), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertFalse(far.watching());
    }

    @Test void theHeadNeverReachesAClientMoreThanFiftyDegreesFromTheBody() {
        for (float facing = -180; facing < 180; facing += 7.3f) {
            var point = new Point(0, 0, 0, facing);
            for (float off = -50; off <= 50; off += .5f) {
                double r = Math.toRadians(facing + off);
                var gaze = HeadTurns.glance(point, PersonTurns.EYE, new Vec3(-Math.sin(r) * 4, PersonTurns.EYE, Math.cos(r) * 4), 8,
                        PersonTurns.HEAD_YAW, PersonTurns.PITCH);
                float head = Mth.unpackDegrees(Mth.packDegrees(gaze.yaw())), body = Mth.unpackDegrees(Mth.packDegrees(facing));
                assertTrue(Math.abs(Mth.wrapDegrees(head - body)) <= StatueTurn.HEAD_LEAD,
                        "facing " + facing + ", viewer at " + off + ": the client would drag the body");
            }
        }
    }

    @Test void theHeadNodsAtMostFortyDegrees() {
        var above = HeadTurns.glance(SOUTH, PersonTurns.EYE, new Vec3(0, PersonTurns.EYE + 6, 1), 8, PersonTurns.HEAD_YAW, PersonTurns.PITCH);
        assertEquals(-PersonTurns.PITCH, above.pitch(), 1e-3);
    }

    @Test void aHeadTurningAloneLooksAsFarAsItCanAtWhoeverHitIt() {
        var gaze = PersonTurns.struck(StandLook.HEAD, SOUTH, eyeAt(120), 24);
        assertTrue(gaze.watching());
        assertTrue(gaze.yaw() > 45 && gaze.yaw() < 50, "held short of the edge: " + gaze.yaw());
        assertEquals(120, PersonTurns.struck(StandLook.BODY, SOUTH, eyeAt(120), 24).yaw(), 1e-3, "a whole body turns all the way");
        assertFalse(PersonTurns.follow(StandLook.STILL, SOUTH, eyeAt(10), 8).watching(), "a still one looks at nobody");
    }

    // ---- Being hit -----------------------------------------------------------------------------------------------

    @Test void theAttackerIsToldWhatABlowTookOff() {
        assertEquals("7", PersonHits.points(7));
        assertEquals("10.5", PersonHits.points(10.5f));
        assertEquals("1.4", PersonHits.points(7 * .2f), "a float's noise is rounded off");
        assertEquals("0.2", PersonHits.points(.2f));
        assertEquals("2", PersonHits.points(1.96f), "rounded to a whole number: no trailing zero");
        assertEquals("伤害 **7**", PersonHits.said(new PersonHits.Blow(7, true, false, false, false)));
        assertEquals("暴击 · 伤害 **10.5**", PersonHits.said(new PersonHits.Blow(10.5f, true, true, false, false)));
    }

    @Test void aBlowTakesOffTheAttackDamageScaledByTheCharge() {
        assertEquals(1, PersonHits.damage(1, 1, false), 1e-6, "an empty hand, fully charged");
        assertEquals(7, PersonHits.damage(7, 1, false), 1e-6, "a diamond sword");
        assertEquals(10.5, PersonHits.damage(7, 1, true), 1e-6, "a critical hit, half again");
        assertEquals(7 * .2, PersonHits.damage(7, 0, false), 1e-6, "no charge: a fifth");
        assertEquals(7 * (.2 + .25 * .8), PersonHits.damage(7, .5f, false), 1e-5);
    }

    @Test void blowsWithinTenTicksOfAHitDoNothing() {
        var health = new PersonHits.Health();
        assertEquals(PersonHits.Outcome.HURT, health.strike(100, 1));
        assertEquals(PersonHits.Outcome.IGNORED, health.strike(105, 1));
        assertEquals(PersonHits.Outcome.IGNORED, health.strike(109, 1));
        assertEquals(19, health.points(109), 1e-6, "an ignored blow takes nothing");
        assertEquals(PersonHits.Outcome.HURT, health.strike(110, 1));
        assertEquals(18, health.points(110), 1e-6);
    }

    @Test void healthIsFullAgainFiveSecondsAfterTheLastHit() {
        var health = new PersonHits.Health();
        health.strike(0, 7);
        health.strike(20, 7);
        assertEquals(6, health.points(20 + PersonHits.Health.REGEN_TICKS - 1), 1e-6);
        assertEquals(PersonHits.Health.MAX, health.points(20 + PersonHits.Health.REGEN_TICKS), 1e-6);
        assertEquals(PersonHits.Outcome.HURT, health.strike(20 + PersonHits.Health.REGEN_TICKS, 7), "a third blow after the pause does not finish it");
    }

    @Test void theLastPointPlaysTheTotemAndAWholeSecondPassesBeforeTheNextHit() {
        var health = new PersonHits.Health();
        assertEquals(PersonHits.Outcome.HURT, health.strike(0, 7));
        assertEquals(PersonHits.Outcome.HURT, health.strike(10, 7));
        assertEquals(PersonHits.Outcome.TOTEM, health.strike(20, 7));
        assertEquals(PersonHits.Health.MAX, health.points(21), 1e-6, "full again");
        assertEquals(PersonHits.Outcome.IGNORED, health.strike(30, 7), "ten ticks are not enough after a totem");
        assertEquals(PersonHits.Outcome.IGNORED, health.strike(39, 7));
        assertEquals(PersonHits.Outcome.HURT, health.strike(40, 7));
        assertEquals(13, health.points(40), 1e-6);
    }

    @Test void exactlyTwentyPointsPlaysTheTotem() {
        var health = new PersonHits.Health();
        for (int i = 0; i < 19; i++) assertEquals(PersonHits.Outcome.HURT, health.strike(i * 10, 1));
        assertEquals(PersonHits.Outcome.TOTEM, health.strike(190, 1));
    }

    // ---- Books ---------------------------------------------------------------------------------------------------

    /** What an author's book is cut to (design 作者展位 3.2): vanilla's title limit, a player name's length of author. */
    @Test void titlesAreCutToVanillasLimitWithoutSplittingACharacter() {
        assertEquals("短名", PersonBodies.cut("短名", 32));
        assertEquals("长".repeat(32), PersonBodies.cut("长".repeat(40), 32));
        // The 32nd unit is the first half of an emoji: the whole emoji goes rather than half of it.
        var emoji = "a".repeat(31) + "😀" + "b";
        assertEquals("a".repeat(31), PersonBodies.cut(emoji, 32));
    }

    @Test void authorsKeepTheirFirstSixteenCharacters() {
        assertEquals("小叶", PersonBodies.firstCodePoints("小叶", 16));
        assertEquals("名".repeat(16), PersonBodies.firstCodePoints("名".repeat(20), 16));
        assertEquals("😀".repeat(16), PersonBodies.firstCodePoints("😀".repeat(20), 16), "code points, not UTF-16 units");
    }
}
