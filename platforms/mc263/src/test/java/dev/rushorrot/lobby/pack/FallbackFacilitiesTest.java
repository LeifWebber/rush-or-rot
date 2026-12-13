package dev.rushorrot.lobby.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.rushorrot.core.lobby.plan.LobbyFunction;
import java.util.List;
import org.junit.jupiter.api.Test;

class FallbackFacilitiesTest {
    private static String notice(LobbyFunction... functions) {
        return FallbackFacilities.notice(new FallbackFacilities.Placed(List.of(), List.of(), List.of(functions)));
    }

    @Test void theNoticeSaysWhereEachStandInWent() {
        assertEquals("大厅包缺少：规则，已在中央落点旁放置临时设施", notice(LobbyFunction.RULES));
        assertEquals("大厅包缺少：寄存柜，已在宝库旁放置临时设施", notice(LobbyFunction.LOCKER));
        assertEquals("大厅包缺少：规则、寄存柜，已放置临时设施：寄存柜在宝库旁，其余在中央落点旁",
                notice(LobbyFunction.RULES, LobbyFunction.LOCKER));
        assertEquals("大厅包缺少：流浪商人，已在复生祭坛旁放置临时设施", notice(LobbyFunction.TRADER));
        assertEquals("大厅包缺少：规则、流浪商人、寄存柜，已放置临时设施：流浪商人在复生祭坛旁，寄存柜在宝库旁，其余在中央落点旁",
                notice(LobbyFunction.RULES, LobbyFunction.TRADER, LobbyFunction.LOCKER));
    }
}
