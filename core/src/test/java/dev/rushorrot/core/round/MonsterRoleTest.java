package dev.rushorrot.core.round;

import static dev.rushorrot.core.round.MonsterRole.CREEPER;
import static dev.rushorrot.core.round.MonsterRole.SKELETON;
import static dev.rushorrot.core.round.MonsterRole.ZOMBIE;
import static org.junit.jupiter.api.Assertions.*;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The roles' declared traits, and the scopes declared by trait, reach exactly what the roles were once listed for (#188). */
class MonsterRoleTest {
    private static final Set<MonsterRole> ALL = Set.of(ZOMBIE, SKELETON, CREEPER);
    private static final Set<MonsterRole> HANDED = Set.of(ZOMBIE, SKELETON);

    @Test void traits() {
        assertEquals(MonsterRole.DEFAULT, ZOMBIE);
        assertEquals(HANDED, MonsterRole.where(MonsterRole::handed));
        assertEquals(HANDED, MonsterRole.where(MonsterRole::undead));
        assertEquals(HANDED, MonsterRole.where(MonsterRole::heralded));
        assertEquals(Set.of(CREEPER), MonsterRole.where(MonsterRole::paidSortie));
        assertEquals(0, ZOMBIE.minQuarryStars());
        assertEquals(0, SKELETON.minQuarryStars());
        assertEquals(3, CREEPER.minQuarryStars());
        // The wallet keeps one paid ticket: every paid role must be the one it belongs to.
        for (var role : MonsterRole.where(MonsterRole::paidSortie)) assertEquals(CreeperTicket.ROLE, role);
    }

    @Test void everyOfferIsSoldToTheRolesItWasListedFor() {
        var listed = new EnumMap<ShopOffer, Set<MonsterRole>>(ShopOffer.class);
        for (var offer : ShopOffer.values()) listed.put(offer, ALL);
        for (var offer : new ShopOffer[] {ShopOffer.ADULT_EGG, ShopOffer.BABY_EGG, ShopOffer.MONSTER_BOX,
                ShopOffer.SOULCATCHER_TIER, ShopOffer.SOULCATCHER_CAPACITY}) listed.put(offer, Set.of(ZOMBIE));
        for (var offer : new ShopOffer[] {ShopOffer.SLOWNESS_ARROWS, ShopOffer.POISON_ARROWS,
                ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_STEADY, ShopOffer.ARMS_HEAVY}) listed.put(offer, Set.of(SKELETON));
        listed.put(ShopOffer.POISON, Set.of(CREEPER));
        listed.put(ShopOffer.TRIAL_KEY, HANDED);
        listed.put(ShopOffer.OMINOUS_KEY, HANDED);
        for (var entry : listed.entrySet()) assertEquals(entry.getValue(), entry.getKey().roles(), entry.getKey().name());
    }

    @Test void everyBrewIsDrawnByTheRolesItWasListedFor() {
        Map<PotionBrew, Set<MonsterRole>> listed = new EnumMap<>(PotionBrew.class);
        for (var brew : PotionBrew.values()) listed.put(brew, ALL);
        listed.put(PotionBrew.WATER_BREATHING, Set.of(CREEPER));
        listed.put(PotionBrew.REGENERATION, Set.of(CREEPER));
        listed.put(PotionBrew.STRENGTH, HANDED);
        listed.put(PotionBrew.BLINDNESS, HANDED);
        for (var entry : listed.entrySet())
            assertEquals(entry.getValue(), MonsterRole.where(entry.getKey()::drawableBy), entry.getKey().name());
    }

    @Test void potionNamesFollowTheUndead() {
        assertEquals("伤害药水", PotionBrew.MENDING.potionName(ZOMBIE));
        assertEquals("伤害药水", PotionBrew.MENDING.potionName(SKELETON));
        assertEquals("治疗药水", PotionBrew.MENDING.potionName(CREEPER));
        assertEquals("治疗药水", PotionBrew.WOUNDING.potionName(ZOMBIE));
        assertEquals("伤害药水", PotionBrew.WOUNDING.potionName(CREEPER));
    }
}
