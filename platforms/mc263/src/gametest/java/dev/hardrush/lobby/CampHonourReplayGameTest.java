package dev.hardrush.lobby;

import dev.hardrush.gametest.TestProperties;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * The camp's honours in ServerReplay's footage (the campHonourReplay suite, which alone runs the production camp beside
 * the locked ServerReplay). Inert elsewhere, and never touches an Arcade class itself, so the baseline loads it without
 * ServerReplay installed.
 */
public final class CampHonourReplayGameTest {
    @GameTest(maxTicks = 12000)
    public void snapshotsKeepTheHonoursTheViewerSees(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_HONOUR_REPLAY)) { test.succeed(); return; }
        CampHonourReplayScenario.snapshotsKeepTheHonoursTheViewerSees(test);
    }
}
