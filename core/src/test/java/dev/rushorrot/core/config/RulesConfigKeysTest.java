package dev.rushorrot.core.config;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins the default rules' key set, which saved rounds carry and must match exactly. The list's header names the
 * snapshot schema it belongs to, so bumping the schema touches this list too, and a key change without a header
 * change stands out in review.
 */
class RulesConfigKeysTest {
    private static final String PINNED = "rule-keys.txt";
    private static final String HEADER = "# snapshot-schema ";

    @Test void defaultRuleKeysMatchThePinnedList() throws IOException {
        List<String> lines;
        try (InputStream in = RulesConfigKeysTest.class.getResourceAsStream(PINNED)) {
            assertNotNull(in, "缺少规则键清单 " + PINNED);
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> !line.isBlank()).toList();
        }
        assertFalse(lines.isEmpty(), "规则键清单是空的");
        String header = lines.getFirst();
        assertTrue(header.startsWith(HEADER), "规则键清单第一行要写成「" + HEADER + "<版本号>」，现在是：" + header);
        assertEquals(currentSchema(), Integer.parseInt(header.substring(HEADER.length()).trim()),
                "规则键清单头部的快照版本要等于 RoundSnapshotCodec.SCHEMA；升快照版本时同步改这一行，并核对下面的键");
        List<String> pinned = lines.subList(1, lines.size());
        assertEquals(pinned.stream().sorted().toList(), pinned, "规则键清单要按字典序排列");
        assertEquals(pinned, new ArrayList<>(RulesConfig.defaults().combatValues().keySet()),
                "规则键集合属于存档格式；增删规则键时要同时升 RoundSnapshotCodec.SCHEMA 和 SqliteRoundStore.SCHEMA_VERSION，"
                        + "然后更新这份清单及其头部（core/src/test/resources/dev/rushorrot/core/config/" + PINNED + "）");
    }

    /** The schema every snapshot is written under: the int right after the magic. */
    private static int currentSchema() {
        var empty = new RoundSnapshot(UUID.randomUUID(), 1, 0, 0, RulesConfig.defaults(), RoundPhase.PREPARING,
                PauseReason.NOT_RUNNING, 0, 0, Map.of(), false, false, null);
        return ByteBuffer.wrap(RoundSnapshotCodec.encode(empty)).getInt(4);
    }
}
