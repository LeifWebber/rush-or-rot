package dev.rushorrot.lobby;

import dev.rushorrot.gametest.TestProperties;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * What the camp shows a viewer in packets only, in ServerReplay's footage (the campReplay suite, which alone runs the
 * production camp beside the locked ServerReplay): the honours, the courtyard models, the podium, the archive, the hunt
 * display and the round runtime's player-list header and footer. Inert elsewhere,
 * and never touches an Arcade class itself, so the baseline loads it without ServerReplay installed.
 */
public final class CampReplayGameTest {
    @GameTest(maxTicks = 12000)
    public void snapshotsKeepTheHonoursTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        CampHonourReplayScenario.snapshotsKeepTheHonoursTheViewerSees(test);
    }

    @GameTest(maxTicks = 12000)
    public void snapshotsKeepTheCourtyardModelsTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        CampModelReplayScenario.snapshotsKeepTheCourtyardModelsTheViewerSees(test);
    }

    @GameTest(maxTicks = 12000)
    public void snapshotsKeepThePodiumTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        CampModelReplayScenario.snapshotsKeepThePodiumTheViewerSees(test);
    }

    @GameTest(maxTicks = 12000)
    public void snapshotsKeepTheArchiveTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        CampModelReplayScenario.snapshotsKeepTheArchiveTheViewerSees(test);
    }

    @GameTest(maxTicks = 12000)
    public void snapshotsKeepTheHuntDisplayTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        CampModelReplayScenario.snapshotsKeepTheHuntDisplayTheViewerSees(test);
    }

    @GameTest(maxTicks = 12000)
    public void snapshotsKeepThePlayerListTextTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_REPLAY)) { test.succeed(); return; }
        TabListReplayScenario.snapshotsKeepThePlayerListTextTheViewerSees(test);
    }
}
