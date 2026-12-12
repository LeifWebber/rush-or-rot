package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Pins the default rules' key set, which saved rounds carry and must match exactly. */
class RulesConfigKeysTest {
    private static final String PINNED = "rule-keys.txt";

    @Test void defaultRuleKeysMatchThePinnedList() throws IOException {
        List<String> pinned;
        try (InputStream in = RulesConfigKeysTest.class.getResourceAsStream(PINNED)) {
            assertNotNull(in, "缺少规则键清单 " + PINNED);
            pinned = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
        }
        assertEquals(pinned.stream().sorted().toList(), pinned, "规则键清单要按字典序排列");
        assertEquals(pinned, new ArrayList<>(RulesConfig.defaults().combatValues().keySet()),
                "规则键集合属于存档格式；增删规则键时要同时升 RoundSnapshotCodec.SCHEMA 和 SqliteRoundStore.SCHEMA_VERSION，"
                        + "然后更新这份清单（core/src/test/resources/dev/rushorrot/core/config/" + PINNED + "）");
    }
}
