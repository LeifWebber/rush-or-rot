package dev.rushorrot.gametest;

import dev.rushorrot.gametest.replay.ReplayCompatScenario;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Rush or Rot beside ServerReplay (the replayCompat suite, which alone loads the locked ServerReplay). Inert elsewhere, and
 * never touches an Arcade class itself, so the baseline loads it without ServerReplay installed.
 */
public final class ReplayCompatGameTest {
    @GameTest(maxTicks = 400)
    public void snapshotsShowDisguisedPlayersAsTheirMonster(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.snapshotsShowDisguisedPlayersAsTheirMonster(test);
    }

    @GameTest(maxTicks = 400)
    public void filmedPlayerWearsTheSkinItsClientShows(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.filmedPlayerWearsTheSkinItsClientShows(test);
    }

    @GameTest(maxTicks = 400)
    public void refilmedPlayerKeepsItsEffects(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.refilmedPlayerKeepsItsEffects(test);
    }

    @GameTest(maxTicks = 400)
    public void peacefulIsWrittenAsEasy(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.peacefulIsWrittenAsEasy(test);
    }

    @GameTest(maxTicks = 400)
    public void disguisedPlayersAreNamedOnlyInTheFootage(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.disguisedPlayersAreNamedOnlyInTheFootage(test);
    }

    @GameTest(maxTicks = 400)
    public void roundMomentsAreMarkedOnTheTimelines(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.roundMomentsAreMarkedOnTheTimelines(test);
    }

    @GameTest(maxTicks = 400)
    public void snapshotsKeepTheGlowTeamTheViewerHolds(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        dev.rushorrot.revival.TotemDropReplayScenario.snapshotsKeepTheGlowTeamTheViewerHolds(test);
    }

    @GameTest(maxTicks = 400)
    public void snapshotsKeepTheChargesTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        dev.rushorrot.revival.TotemTabReplayScenario.snapshotsKeepTheChargesTheViewerSees(test);
    }

    @GameTest(maxTicks = 400)
    public void snapshotsAreWrittenFromLoadedChunksOnly(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.REPLAY_COMPAT)) { test.succeed(); return; }
        ReplayCompatScenario.snapshotsAreWrittenFromLoadedChunksOnly(test);
    }
}
