package dev.rushorrot.monster;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.monster.MonsterHabitat.Site;
import dev.rushorrot.monster.MonsterHabitat.Travel;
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

    private static Site land(Set<EntityType<?>> natives, boolean openSky) { return new Site(false, false, false, openSky, Travel.AFOOT, natives); }
    private static Site mounted(Set<EntityType<?>> natives, boolean openSky) { return new Site(false, false, false, openSky, Travel.RIDING, natives); }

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
        for (var role : dev.rushorrot.core.round.MonsterRole.values())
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
        var sea = new Site(true, false, false, false, Travel.AFOOT, Set.of());
        for (var form : MonsterForm.values()) if (form.zombie())
            assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(form, sea), form.name());
        var netherSea = new Site(true, true, false, true, Travel.AFOOT, DESERT);
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.ZOMBIE, netherSea), "Water outranks the nether");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, sea), "A skeleton under water stays one");
    }

    @Test void theNetherGivesZombifiedPiglins() {
        var nether = new Site(false, true, false, false, Travel.AFOOT, Set.of(EntityTypes.ZOMBIFIED_PIGLIN));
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
        var snow = new Site(false, false, true, true, Travel.AFOOT, PLAINS);
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.SKELETON, snow));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, new Site(false, false, true, false, Travel.AFOOT, PLAINS)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, snow), "Snow turns no zombie");
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.SKELETON, new Site(false, false, true, true, Travel.AFOOT, DESERT)),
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
        assertEquals(MonsterForm.STRAY, MonsterHabitat.sortie(MonsterForm.BOGGED, new Site(false, false, true, true, Travel.AFOOT, DESERT)));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.STRAY, land(PLAINS, true)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(PLAINS, true)));
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, land(PLAINS, true)));
    }

    @Test void aRetrackKeepsAVariantTheSortieAlreadyIs() {
        assertEquals(MonsterForm.STRAY, MonsterHabitat.retrack(MonsterForm.STRAY, land(DESERT, true)));
        assertEquals(MonsterForm.BOGGED, MonsterHabitat.retrack(MonsterForm.BOGGED, new Site(false, false, true, true, Travel.AFOOT, DESERT)));
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED, land(DESERT, true)), "A drowned ashore stays one");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, land(PLAINS, true)));
        assertEquals(MonsterForm.PARCHED, MonsterHabitat.retrack(MonsterForm.SKELETON, land(DESERT, true)), "A base form still turns");
    }

    @Test void aZombifiedPiglinIsAZombieAgainOnceItLandsOutsideTheNether() {
        var nether = new Site(false, true, false, false, Travel.AFOOT, Set.of(EntityTypes.ZOMBIFIED_PIGLIN));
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
        var sea = new Site(true, false, false, true, Travel.AFOOT, Set.of());
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, sea));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, sea), "The water converts it natively from here");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, sea), "Out of the nether all the same");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED, sea));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE_HORSEMAN, sea), "A horse is no mount under water");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.retrack(MonsterForm.SKELETON_HORSEMAN, sea));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK_HORSEMAN, new Site(true, false, false, true, Travel.RIDING, DESERT)),
                "A husk horseman is a husk on foot again, not a zombie");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.ZOMBIE, land(DESERT, true)), "Land variants still apply");
    }

    @Test void noLandVariantComesFromUnderWater() {
        var desertWater = new Site(true, false, false, true, Travel.AFOOT, DESERT);
        var snowyWater = new Site(true, false, true, true, Travel.AFOOT, PLAINS);
        var swampWater = new Site(true, false, false, true, Travel.AFOOT, SWAMP);
        for (var site : java.util.List.of(desertWater, snowyWater, swampWater)) {
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, site));
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.STRAY, site), "A parked variant too");
            assertEquals(MonsterForm.SKELETON, MonsterHabitat.retrack(MonsterForm.SKELETON, site));
        }
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, desertWater), "A zombie retracked into desert water");
    }

    /** docs/plan/骑兵形态.md §1: a mounted quarry meets a horseman, on land and outside the nether. */
    @Test void aMountedQuarryMeetsHorsemen() {
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, mounted(PLAINS, true)));
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.sortie(MonsterForm.SKELETON, mounted(PLAINS, false)));
        assertEquals(MonsterForm.CREEPER, MonsterHabitat.sortie(MonsterForm.CREEPER, mounted(PLAINS, true)), "A creeper has no mount");
        // Ahead of every land variant.
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, mounted(DESERT, true)),
                "In the open desert a husk horseman, over the husk");
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, mounted(DESERT, false)),
                "Under cover in the desert a zombie horseman");
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.sortie(MonsterForm.HUSK, mounted(DESERT, true)), "A parked husk too");
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.sortie(MonsterForm.SKELETON, mounted(DESERT, true)), "Over the parched");
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.sortie(MonsterForm.SKELETON, mounted(SWAMP, false)), "Over the bogged");
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.sortie(MonsterForm.SKELETON,
                new Site(false, false, true, true, Travel.RIDING, PLAINS)), "Over the stray");
        // Behind the sea and the nether.
        var sea = new Site(true, false, false, true, Travel.RIDING, PLAINS);
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.ZOMBIE, sea), "Under water a drowned, not a horseman");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, sea));
        var nether = new Site(false, true, false, false, Travel.RIDING, Set.of(EntityTypes.ZOMBIFIED_PIGLIN));
        assertEquals(MonsterForm.ZOMBIFIED_PIGLIN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, nether), "The nether keeps its piglin");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, nether));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, land(PLAINS, true)), "A quarry on foot meets a zombie");
    }

    @Test void aRetrackTurnsOnlyABaseFormIntoAHorsemanAndKeepsOne() {
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.retrack(MonsterForm.ZOMBIE, mounted(PLAINS, true)));
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.retrack(MonsterForm.SKELETON, mounted(PLAINS, true)));
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.retrack(MonsterForm.HUSK, mounted(DESERT, true)),
                "A husk where the zombie would ride as a husk horseman mounts up");
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.retrack(MonsterForm.ZOMBIE, mounted(DESERT, true)));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, mounted(PLAINS, true)), "Elsewhere a husk stays one");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, mounted(DESERT, false)), "and under cover");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED, mounted(DESERT, true)), "A drowned stays one");
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.retrack(MonsterForm.ZOMBIE_HORSEMAN, mounted(DESERT, true)),
                "A zombie horseman in the desert keeps its horse");
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.retrack(MonsterForm.HUSK_HORSEMAN, mounted(PLAINS, false)),
                "and a husk horseman its camel husk anywhere on land");
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.retrack(MonsterForm.ZOMBIFIED_PIGLIN, mounted(DESERT, true)),
                "Out of the nether, the landing judges it as the zombie it is");
        assertEquals(MonsterForm.STRAY, MonsterHabitat.retrack(MonsterForm.STRAY, mounted(PLAINS, true)), "A stray stays one");
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.retrack(MonsterForm.ZOMBIE_HORSEMAN, land(DESERT, true)),
                "A horseman stays one when the quarry got off");
        assertEquals(MonsterForm.SKELETON_HORSEMAN, MonsterHabitat.retrack(MonsterForm.SKELETON_HORSEMAN, land(SWAMP, true)));
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE_HORSEMAN, land(PLAINS, true)),
                "A sortie judges afresh: no horseman is kept");
    }

    /** docs/plan/溺尸骑兵.md §1: a quarry under sail meets a drowned rider rising ahead of it. */
    private static Site underSail(Set<EntityType<?>> natives) { return new Site(true, false, false, true, Travel.SAILING, natives); }

    @Test void aQuarryUnderSailMeetsADrownedRider() {
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.sortie(MonsterForm.ZOMBIE, underSail(PLAINS)));
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.sortie(MonsterForm.ZOMBIE, underSail(DESERT)), "Wherever the sea is");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.ZOMBIE, new Site(true, false, false, true, Travel.AFOOT, PLAINS)),
                "A swimmer or a slow boat meets a drowned, as before");
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.sortie(MonsterForm.ZOMBIE, new Site(false, false, false, true, Travel.SAILING, PLAINS)),
                "Only a landing under water makes one");
        assertEquals(MonsterForm.SKELETON, MonsterHabitat.sortie(MonsterForm.SKELETON, underSail(PLAINS)));
        assertEquals(MonsterForm.CREEPER, MonsterHabitat.sortie(MonsterForm.CREEPER, underSail(PLAINS)));
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.DROWNED_RIDER, new Site(true, false, false, true, Travel.AFOOT, PLAINS)),
                "A sortie judges afresh: no rider is kept");
    }

    @Test void aRetrackUnderSailMakesADrownedRiderOfAZombieOrADrowned() {
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.retrack(MonsterForm.ZOMBIE, underSail(PLAINS)));
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.retrack(MonsterForm.DROWNED, underSail(PLAINS)), "A drowned mounts up");
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.retrack(MonsterForm.ZOMBIE_HORSEMAN, underSail(PLAINS)),
                "A horseman out at sea leaves its horse for a nautilus");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, underSail(DESERT)), "A husk stays one");
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK_HORSEMAN, underSail(DESERT)),
                "A husk horseman out at sea is a husk on foot again, as a husk stays one");
        // A retrack into water still makes no drowned of a zombie (docs/plan/追猎出场与重新循迹.md).
        var drifting = new Site(true, false, false, true, Travel.AFOOT, PLAINS);
        assertEquals(MonsterForm.ZOMBIE, MonsterHabitat.retrack(MonsterForm.ZOMBIE, drifting));
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.retrack(MonsterForm.DROWNED_RIDER, drifting),
                "A rider stays one when the quarry slowed down");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED_RIDER, land(DESERT, true)),
                "Ashore a rider is a drowned again, not a husk");
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.retrack(MonsterForm.DROWNED_RIDER, mounted(PLAINS, true)),
                "nor a horseman");
    }

    @Test void aRiderIsItsBodyOnAMount() {
        assertEquals(net.minecraft.world.entity.EntityTypes.ZOMBIE_HORSE, MonsterForm.ZOMBIE_HORSEMAN.mount());
        assertEquals(net.minecraft.world.entity.EntityTypes.SKELETON_HORSE, MonsterForm.SKELETON_HORSEMAN.mount());
        assertEquals(net.minecraft.world.entity.EntityTypes.CAMEL_HUSK, MonsterForm.HUSK_HORSEMAN.mount());
        assertEquals(net.minecraft.world.entity.EntityTypes.ZOMBIE_NAUTILUS, MonsterForm.DROWNED_RIDER.mount());
        assertEquals(net.minecraft.world.entity.EntityTypes.PARCHED, MonsterForm.HUSK_HORSEMAN.pillion(), "A parched in the back seat");
        assertNull(MonsterForm.ZOMBIE_HORSEMAN.pillion());
        assertNull(MonsterForm.DROWNED_RIDER.pillion());
        assertEquals(MonsterForm.ZOMBIE, MonsterForm.ZOMBIE_HORSEMAN.body());
        assertEquals(MonsterForm.SKELETON, MonsterForm.SKELETON_HORSEMAN.body());
        assertEquals(MonsterForm.HUSK, MonsterForm.HUSK_HORSEMAN.body());
        assertEquals(MonsterForm.DROWNED, MonsterForm.DROWNED_RIDER.body());
        assertEquals(0.7, MonsterForm.HUSK_HORSEMAN.pillionOffset(), "Camel.getPassengerAttachmentPoint: the back seat at z = -0.7");
        assertEquals(0, MonsterForm.ZOMBIE_HORSEMAN.pillionOffset());
        assertEquals("尸壳骑兵", MonsterForm.HUSK_HORSEMAN.label);
        assertEquals(net.minecraft.world.item.Items.CAMEL_HUSK_SPAWN_EGG, MonsterForm.HUSK_HORSEMAN.squad().egg(),
                "A husk horseman's eggs look like a camel husk's");
        for (var form : MonsterForm.values()) {
            if (form.mount() == null) { assertEquals(form, form.body(), form.name()); assertNull(form.pillion()); continue; }
            var body = form.body();
            assertFalse(form.base, "A rider only comes from the landing: " + form);
            assertTrue(body != form && body.mount() == null && body.role == form.role, form.name());
            assertEquals(body.type, form.type, "Its body is its body form's: " + form);
            assertEquals(body.hurtSound, form.hurtSound, form.name());
            assertEquals(body.egg, form.egg, "Its eggs hatch its body's species: " + form);
            assertEquals(body.conversion(), form.conversion(), "The water and the snow turn it as its body: " + form);
            assertNotNull(form.gear, "A rider has gear of its own: " + form);
            assertEquals(form.zombie(), form.squad() != null, "A zombie-line rider, and only it, has squad eggs: " + form);
        }
        assertEquals(MonsterForm.DROWNED.gear.purpose(), MonsterForm.DROWNED_RIDER.gear.purpose(), "The drowned's own trident");
        assertEquals(net.minecraft.world.entity.EquipmentSlot.MAINHAND, MonsterForm.ZOMBIE_HORSEMAN.gear.slot());
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN.gear.purpose(), MonsterForm.HUSK_HORSEMAN.gear.purpose(), "Both hold the bound iron spear");
        assertEquals(net.minecraft.world.entity.EquipmentSlot.HEAD, MonsterForm.SKELETON_HORSEMAN.gear.slot());
        assertEquals("骷髅之弓", MonsterForm.SKELETON_HORSEMAN.bowName);
    }

    /** {@code MonsterHabitat.Site#widest}: a site that gives a form nothing tells that no spot nearby gives it either. */
    @Test void theWidestSiteGivesEveryHorsemanANearbySpotMight() {
        var covered = mounted(PLAINS, false);
        assertEquals(MonsterForm.ZOMBIE_HORSEMAN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, covered));
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.sortie(MonsterForm.ZOMBIE, covered.widest()));
        assertEquals(MonsterForm.HUSK, MonsterHabitat.retrack(MonsterForm.HUSK, covered));
        assertEquals(MonsterForm.HUSK_HORSEMAN, MonsterHabitat.retrack(MonsterForm.HUSK, covered.widest()), "A husk might mount up nearby");
        assertEquals(MonsterForm.STRAY, MonsterHabitat.retrack(MonsterForm.STRAY, covered.widest()), "A stray never rides");
        var sea = new Site(true, false, false, false, Travel.RIDING, PLAINS);
        assertEquals(MonsterForm.DROWNED, MonsterHabitat.sortie(MonsterForm.ZOMBIE, sea.widest()), "The water stays");
        assertEquals(MonsterForm.DROWNED_RIDER, MonsterHabitat.sortie(MonsterForm.ZOMBIE, underSail(PLAINS).widest()),
                "and so does a quarry under sail");
        var onFoot = land(PLAINS, false);
        assertEquals(MonsterForm.HUSK, MonsterHabitat.sortie(MonsterForm.ZOMBIE, onFoot.widest()), "and so does a quarry on foot");
    }

    @Test void aCreeperNeverTurns() {
        for (var site : java.util.List.of(new Site(true, true, true, true, Travel.AFOOT, DESERT), land(SWAMP, true), land(DESERT, true)))
        {
            assertEquals(MonsterForm.CREEPER, MonsterHabitat.sortie(MonsterForm.CREEPER, site));
            assertEquals(MonsterForm.CREEPER, MonsterHabitat.retrack(MonsterForm.CREEPER, site));
        }
    }
}
