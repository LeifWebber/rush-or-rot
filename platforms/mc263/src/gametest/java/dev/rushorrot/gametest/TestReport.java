package dev.rushorrot.gametest;

import net.fabricmc.api.ModInitializer;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GlobalTestReporter;
import net.minecraft.gametest.framework.JUnitLikeTestReporter;
import net.minecraft.gametest.framework.LogTestReporter;
import net.minecraft.gametest.framework.TestReporter;

import javax.xml.parsers.ParserConfigurationException;
import java.io.File;

/**
 * Writes every test's running time to the JUnit-style file named by {@link TestProperties#REPORT}, for
 * scripts/gametest.py. Fabric's own -Dfabric-api.gametest.report-file writes the same file but replaces the log
 * reporter with it, and the log then no longer says when and where a test failed; this one keeps both.
 */
public final class TestReport implements ModInitializer {
    @Override public void onInitialize() {
        var path = System.getProperty(TestProperties.REPORT);
        if (path == null) return;
        TestReporter log = new LogTestReporter(), file;
        try {
            file = new JUnitLikeTestReporter(new File(path));
        } catch (ParserConfigurationException error) {
            throw new IllegalStateException("Cannot prepare the GameTest report " + path, error);
        }
        GlobalTestReporter.replaceWith(new TestReporter() {
            @Override public void onTestFailed(GameTestInfo test) { log.onTestFailed(test); file.onTestFailed(test); }
            @Override public void onTestSuccess(GameTestInfo test) { log.onTestSuccess(test); file.onTestSuccess(test); }
            @Override public void finish() { log.finish(); file.finish(); }
        });
    }
}
