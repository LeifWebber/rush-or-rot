package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.ArrivalText.Death;
import dev.rushorrot.core.lobby.ArrivalText.Title;
import dev.rushorrot.core.lobby.plan.Stay;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Every cell of docs/plan/猎杀成功与阵亡播报.md 1.1 and 1.2. */
class ArrivalTextTest {
    private static final String ALTAR = "站上祭坛 **4** 秒，重返人间";

    @Test void aHuntNamesItsVictim() {
        assertEquals(new Title("猎杀成功", "通过击杀 **Alice** 获得了复生图腾", true), ArrivalText.hunt(List.of("**Alice**"), 1, false));
        assertEquals(new Title("大仇得报", "通过击杀 **Alice** 获得了复生图腾", true), ArrivalText.hunt(List.of("**Alice**"), 1, true));
    }

    @Test void severalVictimsAreCounted() {
        var two = List.of("**Alice**", "**Bob**");
        assertEquals(new Title("猎杀成功", "通过击杀 **Alice** 等 **2** 人获得了 **2** 个复生图腾", true), ArrivalText.hunt(two, 2, false));
        assertEquals(new Title("大仇得报", "通过击杀 **Alice** 等 **2** 人获得了 **2** 个复生图腾", true), ArrivalText.hunt(two, 2, true));
        assertEquals("通过击杀 **Alice** 等 **2** 人获得了 **2** 个复生图腾", ArrivalText.hunt(List.of("**Alice**"), 2, false).subtitle(),
                "A second victim nobody can name is still counted");
        assertEquals("你获得了复生机会", ArrivalText.hunt(List.of(), 1, false).subtitle(), "No victim can be named");
    }

    @Test void seizedTotems() {
        assertEquals(new Title("夺得图腾", "你夺得了 **Alice** 的复生图腾", true), ArrivalText.forcedOut("**Alice**"));
        assertEquals(new Title("夺得图腾", "你获得了复生机会", true), ArrivalText.pickedUp());
    }

    @Test void aHuntedHumanWithItsBelongingsKept() {
        String kept = "你的装备会在下一次复生保留";
        assertEquals(new Title("你被猎杀了", kept, false), death(Death.MONSTER, true, false, true));
        assertEquals(new Title("你被猎杀了", kept, true), death(Death.MONSTER, true, true, true));
        assertEquals(new Title("你被猎杀了", kept, false), death(Death.MONSTER, true, false, false));
        assertEquals(new Title("你被猎杀了", kept, false), death(Death.MONSTER, true, true, false));
    }

    @Test void aHuntedHumanWhoseBelongingsDropped() {
        String hunt = "化身怪物复仇吧！";
        assertEquals(new Title("你被猎杀了", hunt, false), death(Death.MONSTER, false, false, true));
        assertEquals(new Title("你被猎杀了", ALTAR, true), death(Death.MONSTER, false, true, true));
        assertEquals(new Title("你被猎杀了", hunt, false), death(Death.MONSTER, false, false, false));
        assertEquals(new Title("你被猎杀了", hunt, false), death(Death.MONSTER, false, true, false), "Without coins a holder may set out");
    }

    @Test void aHumanKilledByAHuman() {
        String hunt = "**Carol** 击败了你 · 化身怪物复仇吧！";
        assertEquals(new Title("你被击杀了", hunt, false), death(Death.HUMAN, false, false, true));
        assertEquals(new Title("你被击杀了", "**Carol** 击败了你 · " + ALTAR, false), death(Death.HUMAN, false, true, true));
        assertEquals(new Title("你被击杀了", hunt, false), death(Death.HUMAN, false, false, false));
        assertEquals(new Title("你被击杀了", hunt, false), death(Death.HUMAN, false, true, false));
    }

    @Test void anyOtherDeath() {
        String hunt = "化身怪物开始猎杀吧！";
        assertEquals(new Title("你阵亡了", hunt, false), death(Death.OTHER, false, false, true));
        assertEquals(new Title("你阵亡了", ALTAR, false), death(Death.OTHER, false, true, true));
        assertEquals(new Title("你阵亡了", hunt, false), death(Death.OTHER, false, false, false));
        assertEquals(new Title("你阵亡了", hunt, false), death(Death.OTHER, false, true, false));
    }

    @Test void theAltarsSecondsComeFromThePlatform() {
        assertEquals("站上祭坛 **7** 秒，重返人间", ArrivalText.altar(Stay.STAND, 7));
        assertEquals("站上祭坛 **7** 秒，重返人间", ArrivalText.death(Death.OTHER, false, "", true, true, Stay.STAND, 7).subtitle());
    }

    @Test void theAltarIsWordedForHowTheCampBuiltIt() {
        assertEquals("站上祭坛 **4** 秒，重返人间", ArrivalText.altar(Stay.STAND, 4));
        assertEquals("躺上祭坛的床 **4** 秒，重返人间", ArrivalText.altar(Stay.LIE, 4));
        assertEquals("坐上祭坛的席位 **4** 秒，重返人间", ArrivalText.altar(Stay.SIT, 4));
        assertEquals("在祭坛待满 **4** 秒，重返人间", ArrivalText.altar(Stay.ANY, 4));
        for (var stay : Stay.values())
            assertEquals(ArrivalText.altar(stay, 4), ArrivalText.death(Death.OTHER, false, "", true, true, stay, 4).subtitle(),
                    "The title points to the altar the same way: " + stay);
    }

    @Test void monsterLinesWithoutATitle() {
        assertEquals("你在出击中倒下，回到了庭院 · 可以马上再出击", ArrivalText.defeated(List.of(), false));
        assertEquals("你在出击中倒下，回到了庭院 · 苦力怕需重新解锁", ArrivalText.defeated(List.of(), true));
        assertEquals("你在出击中倒下 · **A**、**B** 暂时会提防你，可以先去追猎别人", ArrivalText.defeated(List.of("**A**", "**B**"), false));
        assertEquals("你在出击中倒下 · **A** 暂时会提防你 · 苦力怕需重新解锁", ArrivalText.defeated(List.of("**A**"), true));
        assertEquals("获得 **3** 个复生图腾 · 可在营地祭坛复生", ArrivalText.granted(3));
    }

    @Test void coinReasonsFollowTheCommit() {
        assertEquals(Optional.of("猎杀奖励"), ArrivalText.coinReason("DEATH_BATCH", false, true));
        assertEquals(Optional.of("阵亡奖励"), ArrivalText.coinReason("DEATH_BATCH", false, false));
        assertEquals(Optional.of("启动资金"), ArrivalText.coinReason("DEATH_BATCH", true, false));
        assertEquals("女巫：你生前悬赏 ★★★★☆，这 **22** 枚怪物币拿去，就当启动资金吧～", ArrivalText.startupFund(4, 22));
        assertEquals(Optional.of("逼出图腾奖励"), ArrivalText.coinReason("TOTEM_SAVE", false, true));
        assertEquals(Optional.empty(), ArrivalText.coinReason("MONSTER_DAMAGE_COINS", false, false));
        assertEquals(Optional.of("出击退回"), ArrivalText.coinReason("MONSTER_DEPLOY", false, false));
        assertEquals(Optional.of("出击退回"), ArrivalText.coinReason("MONSTER_SELECTION", false, false));
        assertEquals(Optional.of("管理员发放"), ArrivalText.coinReason("ADMIN_COINS", false, false));
        assertEquals(Optional.of("奖励"), ArrivalText.coinReason("TOTEM_PICKUP", false, true));
    }

    private static Title death(Death death, boolean kept, boolean totem, boolean coins) {
        return ArrivalText.death(death, kept, "**Carol**", totem, coins, Stay.STAND, 4);
    }
}
