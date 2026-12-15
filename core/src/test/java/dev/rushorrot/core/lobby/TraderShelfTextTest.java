package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Deeds;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.StructurePlace;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** docs/plan/复生补给解锁与商人对话.md 1.4, word for word. */
class TraderShelfTextTest {
    @Test void everyLockedSupplyNamesItsUnlock() {
        assertEquals(Optional.of("到过下界要塞或要塞后解锁"), TraderShelfText.unlock(ShopOffer.STRONGHOLD_COMPASS));
        assertEquals(Optional.of("达成过进度「石器时代」后解锁"), TraderShelfText.unlock(ShopOffer.COAL));
        assertEquals(Optional.of("达成过进度「来硬的」后解锁"), TraderShelfText.unlock(ShopOffer.IRON_SWORD));
        assertEquals(Optional.of("达成过进度「瞄准目标」后解锁"), TraderShelfText.unlock(ShopOffer.BOW));
        assertEquals(Optional.of("达成过进度「钻石！」后解锁"), TraderShelfText.unlock(ShopOffer.DIAMOND_AXE));
        assertEquals(Optional.of("达成过进度「结束了？」后解锁"), TraderShelfText.unlock(ShopOffer.BED));
        assertEquals(Optional.of("合成过铁镐后解锁（和村民换到的也算）"), TraderShelfText.unlock(ShopOffer.IRON_PICKAXE));
        assertEquals(Optional.of("合成过钻石靴子后解锁（和村民换到的也算）"), TraderShelfText.unlock(ShopOffer.DIAMOND_BOOTS));
        assertEquals(Optional.of("更充分的探索下界后解锁"), TraderShelfText.unlock(ShopOffer.OBSIDIAN));
        assertEquals(Optional.of("和猪灵交易过后解锁"), TraderShelfText.unlock(ShopOffer.GOLDEN_HELMET));
        assertEquals(Optional.of("亲手击杀过烈焰人后解锁"), TraderShelfText.unlock(ShopOffer.BLAZE_ROD));
        for (var offer : Emeralds.REVIVAL_SHELF)
            assertEquals(offer.unlockedBy().isEmpty(), TraderShelfText.unlock(offer).isEmpty(), offer.toString());
    }

    @Test void onlyFourSuppliesExplainThemselves() {
        assertEquals(List.of("下界：还没到过下界要塞", "主世界：还没到过要塞"),
                TraderShelfText.explanation(ShopOffer.STRONGHOLD_COMPASS, Deeds.NONE));
        var both = Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(1, 2, 3)))
                .with(Deeds.Note.reached(Deed.NETHER_FORTRESS, new StructurePlace(4, 5, 6)));
        assertEquals(List.of("在下界指向你到过的**下界要塞**", "在主世界指向你到过的**要塞**"),
                TraderShelfText.explanation(ShopOffer.STRONGHOLD_COMPASS, both));
        assertEquals(List.of("会有什么作用呢？"), TraderShelfText.explanation(ShopOffer.BELL, Deeds.NONE));
        assertEquals(List.of("复生后，获得更长时间的图腾之力庇护"), TraderShelfText.explanation(ShopOffer.LONGER_BLESSING, Deeds.NONE));
        assertEquals(List.of("复生后身边会有一个原版奖励箱"), TraderShelfText.explanation(ShopOffer.BONUS_CHEST, Deeds.NONE));
        for (var offer : List.of(ShopOffer.SHIELD, ShopOffer.BREAD, ShopOffer.BED, ShopOffer.IRON_HELMET))
            assertEquals(List.of(), TraderShelfText.explanation(offer, Deeds.NONE), offer.toString());
    }
}
