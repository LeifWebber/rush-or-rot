package dev.hardrush.monster;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.monster.MonsterHabitat.Site;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Each form carries everything that differs between species, and the landing table of docs/plan/怪物环境变种.md §1. */
class MonsterFormTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        DESERT = Set.of(EntityTypes.ZOMBIE, EntityTypes.HUSK, EntityTypes.SKELETON, EntityTypes.PARCHED);
        SWAMP = Set.of(EntityTypes.ZOMBIE, EntityTypes.SKELETON, EntityTypes.BOGGED);
        PLAINS = Set.of(EntityTypes.ZOMBIE, EntityTypes.SKELETON, EntityTypes.CREEPER);
    }

    // Assigned after the bootstrap: entity types need the registries.
    private static Set<EntityType<?>> DESERT, SWAMP, PLAINS;

    private static Site land(Set<EntityType<?>> natives, boolean openSky) { return new Site(false, false, false, openSky, natives); }

    @Test void everyFormCarriesWhatItsRoleNeeds() {
        for (var form : MonsterForm.values()) {
            assertNotNull(form.label, form.name());
            assertNotNull(form.hurtSound, form.name());
            assertNotNull(form.deathSound, form.name());
            assertEquals(form.zombie(), form.egg != null, "Zombie-line forms, and only they, hatch eggs: " + form);
            assertEquals(form.skeleton(), form.bowName != null, "Skeleton-line forms, and only they, name a bow: " + form);
            var base = form.baseForm();
            assertTrue(base.base && base.role == form.role, "Every form has a base of its own role: " + form);
            assertEquals(form, MonsterForm.byId(form.id()));
            if (form.conversion() != null) assertEquals(form.role, form.conversion().into().role, "Conversion keeps the role: " + form);
        }
        for (var role : dev.hardrush.core.round.MonsterRole.values())
            assertEquals(1, java.util.Arrays.stream(MonsterForm.values()).filter(form -> form.role == role && form.base).count(),
                    "One selectable form per role: " + role);
    }

    @Test void theNewVariantsAreDeclared() {
        assertEquals(MonsterForm.ZOMBIE, MonsterForm.HUSK.baseForm());
        assertEquals(MonsterForm.ZOMBIE, MonsterForm.ZOMBIFIED_PIGLIN.baseForm());
        assertEquals(MonsterForm.SKELETON, MonsterForm.BOGGED.baseForm());
        assertEquals(MonsterForm.SKELETON, MonsterForm.PARCHED.baseForm());
        assertEquals(.8, MonsterForm.BOGGED.maxHealthScale);
        assertEquals(.8, MonsterForm.PARCHED.maxHealthScale);
        assertEquals(MonsterForm.ZOMBIE, MonsterForm.HUSK.conversion().into());
        assertNull(MonsterForm.ZOMBIFIED_PIGLIN.conversion());
        assertEquals(200, MonsterForm.STRAY.arrowEffect().maxTicks());
        assertEquals(200, MonsterForm.PARCHED.arrowEffect().maxTicks());
        assertEquals(100, MonsterForm.BOGGED.arrowEffect().maxTicks());
        assertNull(MonsterForm.SKELETON.arrowEffect());
    }

    @Test void waterMakesEveryZombieLineBodyADrowned() {
        var sea = new Site(true, false, false, false, Set.of());
        for (var form : MonsterForm.values()) if (form.zombie())
            assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(form, sea), form.name());
        var netherSea = new Site(true, true, false, true, DESERT);
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.ZOMBIE, netherSea), "Water outranks the nether");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, sea), "A skeleton under water stays one");
    }

    @Test void theNetherGivesZombifiedPiglins() {
        var nether = new Site(false, true, false, false, Set.of(EntityTypes.ZOMBIFIED_PIGLIN));
        assertEquals(MonsterForm.ZOMBIFIED_PIGLIN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, nether));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, nether));
        assertEquals(MonsterForm.ZOMBIFIED_PIGLIN, MonsterHabitat.sortie(MonsterForm.HUSK, nether), "A sortie judges a variant afresh");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, nether), "A retrack keeps it");
    }

    @Test void theOpenDesertGivesHusksAndParched() {
        assertEquals(MonsterForm.HUSK, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(DESERT, true)));
        assertEquals(MonsterForm.PARCHED, MonsterHabitat.sortie(MonsterForm.SKELETON, land(DESERT, true)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(DESERT, false)), "Under cover a zombie stays one");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, land(DESERT, false)), "Under cover a skeleton stays one");
    }

    @Test void snowGivesStraysUnderTheSkyOnly() {
        var snow = new Site(false, false, true, true, PLAINS);
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.SKELETON, snow));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, new Site(false, false, true, false, PLAINS)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, snow), "Snow turns no zombie");
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.SKELETON, new Site(false, false, true, true, DESERT)),
                "Snow comes before the desert's parched");
    }

    @Test void swampsGiveBoggedEvenUnderCover() {
        assertEquals(MonsterForm.BOGGED, MonsterHabitat.sortie(MonsterForm.SKELETON, land(SWAMP, true)));
        assertEquals(MonsterForm.BOGGED, MonsterHabitat.sortie(MonsterForm.SKELETON, land(SWAMP, false)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(SWAMP, true)));
    }

    @Test void aSortieLandsAsTheSiteGivesWhateverVariantTheBodyParkedAs() {
        assertEquals(MonsterForm.HUSK, MonsterHabitat.sortie(MonsterForm.DROWNED, land(DESERT, true)), "No drowned out of the sea in a desert");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.DROWNED, land(PLAINS, true)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.HUSK, land(DESERT, false)), "Under cover a parked husk is a zombie");
        assertEquals(MonsterForm.PARCHED, MonsterHabitat.sortie(MonsterForm.STRAY, land(DESERT, true)));
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.BOGGED, new Site(false, false, true, true, DESERT)));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.STRAY, land(PLAINS, true)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(PLAINS, true)));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, land(PLAINS, true)));
    }

    @Test void aRetrackKeepsAVariantTheSortieAlreadyIs() {
        assertEquals(MonsterForm.STRAY, MonsterHabitat.retrack(MonsterForm.STRAY, land(DESERT, true)));
        assertEquals(MonsterForm.BOGGED, MonsterHabitat.retrack(MonsterForm.BOGGED, new Site(false, false, true, true, DESERT)));
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED, land(DESERT, true)), "A drowned ashore stays one");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, land(PLAINS, true)));
        assertEquals(MonsterForm.PARCHED, MonsterHabitat.retrack(MonsterForm.SKELETON, land(DESERT, true)), "A base form still turns");
    }

    @Test void aZombifiedPiglinIsAZombieAgainOnceItLandsOutsideTheNether() {
        var nether = new Site(false, true, false, false, Set.of(EntityTypes.ZOMBIFIED_PIGLIN));
        assertEquals(MonsterForm.ZOMBIFIED_PIGLIN, MonsterHabitat.sortie(MonsterForm.ZOMBIFIED_PIGLIN, nether), "At home it stays one");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIFIED_PIGLIN, land(PLAINS, true)));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.sortie(MonsterForm.ZOMBIFIED_PIGLIN, land(DESERT, true)),
                "Back as a zombie, the landing turns it like any zombie");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, land(PLAINS, true)), "A retrack's landing too");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, land(DESERT, true)));
        assertEquals(MonsterForm.ZOMBIFIED_PIGLIN, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, nether));
        assertTrue(MonsterForm.HUSK.staysAt(land(PLAINS, true)) && MonsterForm.DROWNED.staysAt(nether), "Other variants keep themselves");
    }

    @Test void aRetrackIntoWaterRisesAsNoDrowned() {
        var sea = new Site(true, false, false, true, Set.of());
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, sea));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, sea), "The water converts it natively from here");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, sea), "Out of the nether all the same");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED, sea));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.ZOMBIE, land(DESERT, true)), "Land variants still apply");
    }

    @Test void noLandVariantComesFromUnderWater() {
        var desertWater = new Site(true, false, false, true, DESERT);
        var snowyWater = new Site(true, false, true, true, PLAINS);
        var swampWater = new Site(true, false, false, true, SWAMP);
        for (var site : java.util.List.of(desertWater, snowyWater, swampWater)) {
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, site));
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.STRAY, site), "A parked variant too");
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.retrack(MonsterForm.SKELETON, site));
        }
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, desertWater), "A zombie retracked into desert water");
    }

    @Test void aCreeperNeverTurns() {
        for (var site : java.util.List.of(new Site(true, true, true, true, DESERT), land(SWAMP, true), land(DESERT, true)))
        {
            assertEquals(MonsterForm.CREEPER, MonsterHabitat.sortie(MonsterForm.CREEPER, site));
            assertEquals(MonsterForm.CREEPER, MonsterHabitat.retrack(MonsterForm.CREEPER, site));
        }
    }
}
