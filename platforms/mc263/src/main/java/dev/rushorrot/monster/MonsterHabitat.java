package dev.rushorrot.monster;

import dev.rushorrot.world.RoundWorldRouting;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;

/**
 * Which body a monster lands in (docs/plan/怪物环境变种.md §1): the variant vanilla would have spawned at the
 * landing site instead. Judged only when a body is put down somewhere new, never along the way, and every such landing
 * judges afresh ({@link #sortie}): a sortie's, a parked body's resume and a retrack's alike. Whatever variant the body
 * was before, the site alone decides: a drowned retracked ashore is a zombie again (2026-12-11), as a parked drowned
 * resuming ashore always was.
 */
public final class MonsterHabitat {
    private MonsterHabitat() {}

    /**
     * What a landing site is like.
     * @param submerged a landing under water ({@code SafeDeployment.Result.submerged()})
     * @param nether the round's nether, whatever the level is called
     * @param snowing snow, not rain, falls at the feet
     * @param openSky the feet see the sky
     * @param travel how the quarry gets away ({@code SafeDeployment.travel}): on a mount, the body may land as a rider
     *        that keeps up (docs/plan/骑兵形态.md §1, docs/plan/溺尸骑兵.md §1)
     * @param natives the monsters the biome's own spawn table lists there
     */
    public record Site(boolean submerged, boolean nether, boolean snowing, boolean openSky, Travel travel,
                       Set<EntityType<?>> natives) {
        public Site { java.util.Objects.requireNonNull(travel); natives = Set.copyOf(natives); }
        /** Whether the biome spawns {@code type} as a monster. */
        public boolean hosts(EntityType<?> type) { return natives.contains(type); }
        /** The quarry rides a live mount on land. */
        public boolean mounted() { return travel == Travel.RIDING; }
        /** The quarry cruises the sea aboard something, faster than a drowned swims. */
        public boolean sailing() { return travel == Travel.SAILING; }
        /**
         * This site with everything another dry spot nearby might add: the sky open, snow falling, every form's species
         * native. What the site shares with every spot of its dimension and its quarry (water, the nether, how the
         * quarry travels) stays. No {@linkplain MonsterForm#landing landing} asks for what a site lacks, so a form that
         * lands nowhere here lands on no nearby spot either.
         */
        public Site widest() {
            var all = new HashSet<EntityType<?>>(natives);
            for (var form : MonsterForm.values()) all.add(form.type);
            return new Site(submerged, nether, true, true, travel, all);
        }
        /** This site met by a quarry on foot: what the same spot makes of a body that brings no mount along. */
        public Site afoot() { return new Site(submerged, nether, snowing, openSky, Travel.AFOOT, natives); }
    }

    /**
     * How the quarry gets away, as far as which rider meets it goes. {@code RIDING}: on a live mount on land (a horse, a
     * camel, a pig). {@code SAILING}: out at sea aboard something, a boat or a creature, at full speed (faster than
     * {@code SafeDeployment.DRIFTING_SPEED}). {@code AFOOT}: everything else, a slow boat and a swimmer included.
     */
    public enum Travel { AFOOT, RIDING, SAILING }

    /**
     * The site at {@code feet} in {@code level}; {@code submerged} comes from the deployment search, {@code travel} from
     * the quarry ({@code SafeDeployment.travel}).
     */
    public static Site at(ServerLevel level, BlockPos feet, boolean submerged, Travel travel) {
        boolean nether = Level.NETHER.equals(RoundWorldRouting.semanticDimension(level));
        boolean snowing = level.getBiome(feet).value().getPrecipitationAt(feet, level.getSeaLevel()) == Biome.Precipitation.SNOW;
        var natives = new HashSet<EntityType<?>>();
        for (var spawner : level.environmentAttributes().getValue(EnvironmentAttributes.NATURAL_MOB_SPAWNS, feet)
                .getMobsToSpawn(MobCategory.MONSTER).unwrap()) natives.add(spawner.value().type());
        return new Site(submerged, nether, snowing, level.canSeeSky(feet), travel, natives);
    }

    /**
     * The form a body of {@code current}'s role lands as at {@code site}, on any landing: whatever variant it was
     * before, the site alone decides, starting from the role's base form. The first variant of the role, in
     * {@link MonsterForm} declaration order, whose {@linkplain MonsterForm#landing landing} suits the site; else the base
     * form. A lightning charge is no form and stays with a creeper.
     */
    public static MonsterForm sortie(MonsterForm current, Site site) {
        var base = current.baseForm();
        for (var form : MonsterForm.values())
            if (form.role == base.role && form.landing() != null && form.landing().test(site)) return form;
        return base;
    }
}
