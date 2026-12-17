package dev.rushorrot.gametest;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * The server-wide rules a test may rely on, or keep changed, for longer than one of its own callbacks.
 *
 * <p>The tests of one batch run side by side on one server and share its difficulty and game rules. Inside one
 * callback a test may change such a rule and put it back, since no other test runs in between. A rule that has to
 * hold across ticks belongs to the test's environment instead: vanilla runs each environment's tests in batches of
 * their own, sets its rules before a batch and restores them after it. A test that changes a rule in one tick and
 * restores it in a later one breaks whichever test of its batch needs that rule meanwhile, and which tests share a
 * batch changes whenever one is added or the selection is narrowed.
 *
 * <p>The definitions are {@code data/rush_or_rot_gametest/test_environment/*.json}.
 */
public final class TestEnvironments {
    /**
     * Hard difficulty with mob griefing on, where every monster hand works: digging and knocking need mob griefing held
     * across ticks. The monster side plays as on hard on any difficulty (MonsterDifficulty); hard keeps the wild around
     * these tests as strong as the monsters, and the tests that switch the difficulty within one callback have one
     * known value to restore.
     */
    public static final String HARD_MOB_GRIEFING = "rush_or_rot_gametest:hard_mob_griefing";
    /** Mob griefing off, for a blast that runs its real fuse over server ticks and must leave the shared ground whole. */
    public static final String NO_MOB_GRIEFING = "rush_or_rot_gametest:no_mob_griefing";
    /**
     * No rule changed: a batch of its own for a test that configures the camp's per-server services (CampKit, the
     * locker) with its own record over several ticks. Every camp service ticks every player on the server, so in the
     * default batch another test configuring them (CampTrophyGameTest) would project its record onto this one's bodies.
     */
    public static final String CAMP_SERVICES = "rush_or_rot_gametest:camp_services";

    private TestEnvironments() {}

    /** Stops a fixture whose test is not declared in {@link #HARD_MOB_GRIEFING} before it touches the server. */
    public static void requireHardMobGriefing(ServerLevel level) {
        if (level.getDifficulty() != Difficulty.HARD || !level.getGameRules().get(GameRules.MOB_GRIEFING))
            throw new IllegalStateException("This test needs @GameTest(environment = TestEnvironments.HARD_MOB_GRIEFING)");
    }

    /**
     * Back to what {@link #HARD_MOB_GRIEFING} set, for a test that failed between changing a rule and putting it
     * back: the rest of its batch still relies on the environment.
     */
    public static void restoreHardMobGriefing(ServerLevel level) {
        level.getServer().setDifficulty(Difficulty.HARD, true);
        level.getGameRules().set(GameRules.MOB_GRIEFING, true, level.getServer());
    }
}
