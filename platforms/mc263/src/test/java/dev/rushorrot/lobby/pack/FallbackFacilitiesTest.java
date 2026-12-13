package dev.rushorrot.lobby.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.rushorrot.core.lobby.plan.FallbackSites.Beside;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import java.util.List;
import org.junit.jupiter.api.Test;

class FallbackFacilitiesTest {
    private static String notice(FallbackFacilities.Site... sites) {
        return FallbackFacilities.notice(new FallbackFacilities.Placed(List.of(), List.of(), List.of(sites)));
    }
    private static FallbackFacilities.Site at(LobbyFunction f, Beside beside) { return new FallbackFacilities.Site(f, beside); }

    @Test void theNoticeSaysWhereEachStandInWent() {
        var rules = at(LobbyFunction.RULES, Beside.CENTRAL);
        var locker = at(LobbyFunction.LOCKER, Beside.VAULTS);
        var trader = at(LobbyFunction.TRADER, Beside.ALTAR);
        assertEquals("大厅包缺少：规则，已在中央落点旁放置临时设施", notice(rules));
        assertEquals("大厅包缺少：寄存柜，已在宝库旁放置临时设施", notice(locker));
        assertEquals("大厅包缺少：规则、寄存柜，已放置临时设施：寄存柜在宝库旁，其余在中央落点旁", notice(rules, locker));
        assertEquals("大厅包缺少：流浪商人，已在复生祭坛旁放置临时设施", notice(trader));
        assertEquals("大厅包缺少：规则、流浪商人、寄存柜，已放置临时设施：流浪商人在复生祭坛旁，寄存柜在宝库旁，其余在中央落点旁",
                notice(rules, trader, locker));
    }

    @Test void aStandInWithNoRoomWhereItBelongsIsToldBesideTheCentralLanding() {
        var rules = at(LobbyFunction.RULES, Beside.CENTRAL);
        assertEquals("大厅包缺少：流浪商人，已在中央落点旁放置临时设施（复生祭坛旁没有空地，可在工坊草稿里补上流浪商人）",
                notice(at(LobbyFunction.TRADER, Beside.CENTRAL)));
        assertEquals("大厅包缺少：寄存柜，已在中央落点旁放置临时设施（宝库旁没有空地，可在工坊草稿里补上寄存柜）",
                notice(at(LobbyFunction.LOCKER, Beside.CENTRAL)));
        assertEquals("大厅包缺少：规则、流浪商人、寄存柜，已放置临时设施：寄存柜在宝库旁，其余在中央落点旁（复生祭坛旁没有空地，可在工坊草稿里补上流浪商人）",
                notice(rules, at(LobbyFunction.TRADER, Beside.CENTRAL), at(LobbyFunction.LOCKER, Beside.VAULTS)));
        assertEquals("大厅包缺少：流浪商人、寄存柜，已在中央落点旁放置临时设施（复生祭坛旁没有空地，可在工坊草稿里补上流浪商人；宝库旁没有空地，可在工坊草稿里补上寄存柜）",
                notice(at(LobbyFunction.TRADER, Beside.CENTRAL), at(LobbyFunction.LOCKER, Beside.CENTRAL)));
    }
}
