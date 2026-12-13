package dev.rushorrot.monster;

import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.notice.ItemText;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Unit;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * A body can change species without changing the selected role or sortie. Everything that differs between
 * species lives here, so a new species is one more constant.
 * <p>
 * Declaration order is the priority of {@linkplain #landing() landings}: where two variants of a role would both
 * suit a landing site, the one declared first wins (docs/plan/怪物环境变种.md §1).
 */
public enum MonsterForm {
    ZOMBIE(MonsterRole.ZOMBIE, EntityTypes.ZOMBIE, "僵尸", true,
            SoundEvents.ZOMBIE_AMBIENT, SoundEvents.ZOMBIE_HURT, SoundEvents.ZOMBIE_DEATH, null, Items.ZOMBIE_SPAWN_EGG, null, 1),
    // Drowned.finalizeSpawn: a trident-holding drowned spawns riding a zombie nautilus half the time. The body is a
    // drowned's in every respect, its trident included; only its mount sets it apart (docs/plan/溺尸骑兵.md §2).
    // Declared ahead of the drowned, so that a landing under sail makes a rider rather than a drowned.
    DROWNED_RIDER(MonsterRole.ZOMBIE, EntityTypes.DROWNED, "溺尸骑兵", false,
            SoundEvents.DROWNED_AMBIENT, SoundEvents.DROWNED_HURT, SoundEvents.DROWNED_DEATH, null, Items.DROWNED_SPAWN_EGG,
            seaTrident(), 1),
    DROWNED(MonsterRole.ZOMBIE, EntityTypes.DROWNED, "溺尸", false,
            SoundEvents.DROWNED_AMBIENT, SoundEvents.DROWNED_HURT, SoundEvents.DROWNED_DEATH, null, Items.DROWNED_SPAWN_EGG,
            seaTrident(), 1),
    // ZombifiedPiglin.populateDefaultEquipmentSlots: the golden sword; unbreakable, as a native mob never wears its weapon out.
    ZOMBIFIED_PIGLIN(MonsterRole.ZOMBIE, EntityTypes.ZOMBIFIED_PIGLIN, "僵尸猪灵", false,
            SoundEvents.ZOMBIFIED_PIGLIN_AMBIENT, SoundEvents.ZOMBIFIED_PIGLIN_HURT, SoundEvents.ZOMBIFIED_PIGLIN_DEATH, null,
            Items.ZOMBIFIED_PIGLIN_SPAWN_EGG, new Gear(MonsterRoles.PIGLIN_SWORD, EquipmentSlot.MAINHAND, MonsterForm::piglinSword, null), 1),
    // Husk.finalizeSpawn: a husk spawning naturally where a camel husk fits rides one now and then, holding an iron spear,
    // a parched in the back seat. Declared ahead of the zombie horseman: where both would land, the desert's own wins.
    HUSK_HORSEMAN(MonsterRole.ZOMBIE, EntityTypes.HUSK, "尸壳骑兵", false,
            SoundEvents.HUSK_AMBIENT, SoundEvents.HUSK_HURT, SoundEvents.HUSK_DEATH, null, Items.HUSK_SPAWN_EGG,
            new Gear(MonsterRoles.HORSEMAN_SPEAR, EquipmentSlot.MAINHAND, () -> horsemanSpear("尸壳骑兵"), null), 1),
    // ZombieHorse.finalizeSpawn: a zombie horse spawning naturally carries a zombie holding an iron spear. The body is a
    // zombie's in every respect; only its mount and its spear set it apart (docs/plan/骑兵形态.md §2).
    ZOMBIE_HORSEMAN(MonsterRole.ZOMBIE, EntityTypes.ZOMBIE, "僵尸骑兵", false,
            SoundEvents.ZOMBIE_AMBIENT, SoundEvents.ZOMBIE_HURT, SoundEvents.ZOMBIE_DEATH, null, Items.ZOMBIE_SPAWN_EGG,
            new Gear(MonsterRoles.HORSEMAN_SPEAR, EquipmentSlot.MAINHAND, () -> horsemanSpear("僵尸骑兵"), null), 1),
    HUSK(MonsterRole.ZOMBIE, EntityTypes.HUSK, "尸壳", false,
            SoundEvents.HUSK_AMBIENT, SoundEvents.HUSK_HURT, SoundEvents.HUSK_DEATH, null, Items.HUSK_SPAWN_EGG, null, 1),
    SKELETON(MonsterRole.SKELETON, EntityTypes.SKELETON, "骷髅", true,
            SoundEvents.SKELETON_AMBIENT, SoundEvents.SKELETON_HURT, SoundEvents.SKELETON_DEATH, "骷髅之弓", null, null, 1),
    // SkeletonTrapGoal.createSkeleton: the skeleton trap's rider wears an iron helmet where its head is bare (§3).
    SKELETON_HORSEMAN(MonsterRole.SKELETON, EntityTypes.SKELETON, "骷髅骑兵", false,
            SoundEvents.SKELETON_AMBIENT, SoundEvents.SKELETON_HURT, SoundEvents.SKELETON_DEATH, "骷髅之弓", null,
            new Gear(MonsterRoles.HORSEMAN_HELMET, EquipmentSlot.HEAD, MonsterForm::horsemanHelmet, null), 1),
    STRAY(MonsterRole.SKELETON, EntityTypes.STRAY, "流浪者", false,
            SoundEvents.STRAY_AMBIENT, SoundEvents.STRAY_HURT, SoundEvents.STRAY_DEATH, "流浪者之弓", null, null, 1),
    // Bogged and parched pay for their arrows with vanilla's 16 of 20 health (Bogged/Parched.createAttributes).
    PARCHED(MonsterRole.SKELETON, EntityTypes.PARCHED, "焦骸", false,
            SoundEvents.PARCHED_AMBIENT, SoundEvents.PARCHED_HURT, SoundEvents.PARCHED_DEATH, "焦骸之弓", null, null, .8),
    BOGGED(MonsterRole.SKELETON, EntityTypes.BOGGED, "沼骸", false,
            SoundEvents.BOGGED_AMBIENT, SoundEvents.BOGGED_HURT, SoundEvents.BOGGED_DEATH, "沼骸之弓", null, null, .8),
    /** The silent one: no ambient sound gives a creeper away. */
    CREEPER(MonsterRole.CREEPER, EntityTypes.CREEPER, "苦力怕", true,
            null, SoundEvents.CREEPER_HURT, SoundEvents.CREEPER_DEATH, null, null, null, 1);

    static {
        // Every body sees in the dark (docs/plan/怪物夜视.md).
        for (var form : values()) form.ownEffects = List.of(MobEffects.NIGHT_VISION);

        Predicate<ServerPlayer> soaked = player -> player.isEyeInFluid(FluidTags.WATER);
        ZOMBIE.conversion = new Conversion(soaked, DROWNED, SoundEvents.ZOMBIE_CONVERTED_TO_DROWNED, "泡在水里会慢慢化身溺尸");
        // Husk.convertsToWhenDrowning: a husk soaks back into a zombie first, which soaks on into a drowned.
        HUSK.conversion = new Conversion(soaked, ZOMBIE, SoundEvents.HUSK_CONVERTED_TO_ZOMBIE, "泡在水里会慢慢变回僵尸");
        SKELETON.conversion = new Conversion(player -> player.isInPowderSnow, STRAY,
                SoundEvents.SKELETON_CONVERTED_TO_STRAY, "陷在细雪里会慢慢化身流浪者");

        // Where vanilla would have spawned the variant instead (natural_mob_spawns and SpawnPlacements), judged afresh
        // on every landing (MonsterHabitat#sortie). Water comes first: a husk cannot fight under water. A drowned
        // belongs to the water as a zombified piglin to the nether: put down anywhere else, it is a zombie again.
        // A quarry cruising the sea meets a drowned rider rising ahead of it: a drowned alone falls behind a boat at
        // full speed (docs/plan/溺尸骑兵.md §1).
        DROWNED_RIDER.landing = site -> site.submerged() && site.sailing();
        DROWNED.landing = MonsterHabitat.Site::submerged;
        ZOMBIFIED_PIGLIN.landing = MonsterHabitat.Site::nether;
        // The land variants spawn on land only: no landing under water makes one. Every landing asks only for what a
        // site has (the sky, snow, a native), never for what it lacks (MonsterHabitat.Site#widest relies on it).
        HUSK.landing = site -> !site.submerged() && site.openSky() && site.hosts(EntityTypes.HUSK);
        STRAY.landing = site -> !site.submerged() && site.snowing() && site.openSky();
        PARCHED.landing = site -> !site.submerged() && site.openSky() && site.hosts(EntityTypes.PARCHED);
        // Monster.checkMonsterSpawnRules: a bogged needs no sky.
        BOGGED.landing = site -> !site.submerged() && site.hosts(EntityTypes.BOGGED);

        // The only riders vanilla has, each in the body it rides in. On land, ZombieHorse.finalizeSpawn,
        // SkeletonTrapGoal, and Husk.finalizeSpawn's camel husk with a parched behind its rider (docs/plan/骑兵形态.md);
        // a zombie line horseman's own adult eggs turn into eggs of the same squad (§6).
        HUSK_HORSEMAN.cavalry(HUSK, EntityTypes.CAMEL_HUSK, EntityTypes.PARCHED, 0.7,
                new Squad(Items.CAMEL_HUSK_SPAWN_EGG, "骆驼尸壳驮着手持铁矛的尸壳，后座载着焦骸"));
        ZOMBIE_HORSEMAN.cavalry(ZOMBIE, EntityTypes.ZOMBIE_HORSE, null, 0,
                new Squad(Items.ZOMBIE_HORSE_SPAWN_EGG, "僵尸马驮着手持铁矛的僵尸"));
        SKELETON_HORSEMAN.cavalry(SKELETON, EntityTypes.SKELETON_HORSE, null, 0, null);
        // Drowned.finalizeSpawn's zombie nautilus, at sea (docs/plan/溺尸骑兵.md).
        DROWNED_RIDER.rides(EntityTypes.ZOMBIE_NAUTILUS, DROWNED,
                new Squad(Items.ZOMBIE_NAUTILUS_SPAWN_EGG, "僵尸鹦鹉螺驮着手持三叉戟的溺尸"));

        // Vanilla's own arrow effects (Stray/Bogged/Parched.getArrow), capped for a player's arrows (§3).
        STRAY.arrowEffect = new ArrowEffect(MobEffects.SLOWNESS, 200);
        PARCHED.arrowEffect = new ArrowEffect(MobEffects.WEAKNESS, 200);
        BOGGED.arrowEffect = new ArrowEffect(MobEffects.POISON, 100);
    }

    /** Native conversion: while {@code exposed}, the body slowly turns {@code into}; the first soak of a round shows {@code hint}. */
    public record Conversion(Predicate<ServerPlayer> exposed, MonsterForm into, SoundEvent sound, String hint) {}
    /**
     * Gear the form always has, bound under {@code purpose}: a weapon ({@code slot} a hand) it holds, or a piece of armour
     * it wears where that slot is bare. {@code item} makes a fresh unbound one. {@code hint} is its action-bar usage while
     * held, null when it needs none. Leaving the form takes it back.
     */
    public record Gear(String purpose, EquipmentSlot slot, Supplier<ItemStack> item, String hint) {
        /** Worn rather than held. */
        public boolean worn() { return slot.getType() == EquipmentSlot.Type.HUMANOID_ARMOR; }
    }
    /** The effect the native model puts on its arrows, and the longest a player's arrow carries it. */
    public record ArrowEffect(Holder<MobEffect> effect, int maxTicks) {}
    /**
     * What a zombie-line rider's eggs let out (docs/plan/骑兵形态.md §6): a native rider of its kind on its mount, both
     * companions. {@code egg} is the egg's look, the mount's own spawn egg; {@code description} says what hatches.
     */
    public record Squad(Item egg, String description) {}

    public final MonsterRole role;
    public final EntityType<? extends Mob> type;
    /** What players call it, e.g. 溺尸. */
    public final String label;
    /** Selectable on its own; a variant only comes from the environment. */
    public final boolean base;
    /** Null for a form vanilla keeps silent. */
    public final SoundEvent ambientSound;
    public final SoundEvent hurtSound, deathSound;
    /** Null for forms without a bow skill. */
    public final String bowName;
    /** The companion egg of zombie-line forms, null otherwise; it hatches this form's own species. */
    public final Item egg;
    /** Null for forms without gear of their own. */
    public final Gear gear;
    /** Multiplies the role's configured max health. */
    public final double maxHealthScale;
    /**
     * The native species never catches fire nor takes fire, lava or magma damage ({@code EntityType.fireImmune}): the
     * body is immune the same native way ({@code MonsterFireImmuneMixin}), not through a potion effect, so it never
     * burns visibly and a fire resistance it drinks stays its own.
     */
    public final boolean fireImmune;
    private Conversion conversion;
    private Predicate<MonsterHabitat.Site> landing;
    private ArrowEffect arrowEffect;
    private List<Holder<MobEffect>> ownEffects;
    private EntityType<? extends Mob> mount;
    private EntityType<? extends Mob> pillion;
    private double pillionOffset;
    private MonsterForm body = this;
    private Squad squad;

    MonsterForm(MonsterRole role, EntityType<? extends Mob> type, String label, boolean base, SoundEvent ambientSound,
                SoundEvent hurtSound, SoundEvent deathSound, String bowName, Item egg, Gear gear, double maxHealthScale) {
        this.role = role; this.type = type; this.label = label; this.base = base; this.ambientSound = ambientSound;
        this.hurtSound = hurtSound; this.deathSound = deathSound; this.bowName = bowName; this.egg = egg;
        this.gear = gear; this.maxHealthScale = maxHealthScale; this.fireImmune = type.fireImmune();
    }
    public boolean zombie() { return role == MonsterRole.ZOMBIE; }
    public boolean skeleton() { return role == MonsterRole.SKELETON; }
    public String id() { return name().toLowerCase(java.util.Locale.ROOT); }
    /** Null when the environment never turns this form. */
    public Conversion conversion() { return conversion; }
    /** The landing sites where the role's body lands as this form ({@link MonsterHabitat#sortie}); null when none does. */
    public Predicate<MonsterHabitat.Site> landing() { return landing; }
    /**
     * The mount this form rides into battle on, a rider's own (docs/plan/骑兵形态.md §4): a horse, or a drowned
     * rider's zombie nautilus; null for a form on foot. Its rider keeps this form even once the mount is gone.
     */
    public EntityType<? extends Mob> mount() { return mount; }
    /**
     * The companion that rides behind the rider on a fresh mount, as a parched behind a husk on a camel husk
     * ({@code Husk.finalizeSpawn}); null for a mount with one seat or none.
     */
    public EntityType<? extends Mob> pillion() { return pillion; }
    /**
     * How far behind the middle of its {@link #mount()} the {@link #pillion()} sits, in blocks; 0 without one. A camel
     * husk's second seat: {@code Camel.getPassengerAttachmentPoint}, z = -0.7.
     */
    public double pillionOffset() { return pillionOffset; }
    /**
     * The form whose body this is: a rider rides in its walking form's body (a husk horseman a husk's, a drowned rider
     * a drowned's) and is that form again once it leaves the saddle for good; every other form is its own.
     */
    public MonsterForm body() { return body; }
    /** What this rider's eggs let out; null for a form whose eggs are its body's own, or that has none. */
    public Squad squad() { return squad; }
    private void rides(EntityType<? extends Mob> mount, MonsterForm body, Squad squad) {
        if (body.type != type) throw new IllegalStateException(this + " must have " + body + "'s body");
        this.mount = mount; this.body = body; this.squad = squad;
    }

    /**
     * Makes this form the horseman of {@code walker} on land ({@link #rides}): its sounds and its native conversions
     * are the walker's (§2, §3); it lands where a mounted quarry is met on dry land outside the nether, ahead of every
     * land variant (§1), and where a variant walker would land too; any other landing judges the body afresh, its mount
     * sent away. A {@code pillion} companion of its own rides {@code pillionOffset} behind the middle of the mount.
     */
    private void cavalry(MonsterForm walker, EntityType<? extends Mob> mount, EntityType<? extends Mob> pillion,
                         double pillionOffset, Squad squad) {
        rides(mount, walker, squad);
        this.pillion = pillion; this.pillionOffset = pillionOffset;
        conversion = walker.conversion;
        Predicate<MonsterHabitat.Site> cavalry = site -> site.mounted() && !site.submerged() && !site.nether();
        landing = walker.landing == null ? cavalry : cavalry.and(walker.landing);
    }
    /** Null when the form's arrows carry nothing of their own. */
    public ArrowEffect arrowEffect() { return arrowEffect; }
    /**
     * The effects this body carries of its own for as long as it is this form: infinite, without particles, with
     * an icon ({@link MonsterRoles#intrinsic}). Leaving the form, or the body, takes them away.
     */
    public List<Holder<MobEffect>> ownEffects() { return ownEffects; }
    /** Whether {@code effect} is of a kind this form carries of its own. */
    public boolean carries(Holder<MobEffect> effect) { return ownEffects.stream().anyMatch(effect::equals); }
    /** Whether some form carries {@code effect} of its own. */
    public static boolean anyCarries(Holder<MobEffect> effect) {
        for (var form : values()) if (form.carries(effect)) return true;
        return false;
    }
    /** The form whose {@link Gear} {@code stack} is, bound to {@code player}'s sortie; null for anything else. */
    public static MonsterForm outfitting(ServerPlayer player, ItemStack stack) {
        for (var form : values()) if (form.gear != null && MonsterItems.matches(player, stack, form.gear.purpose())) return form;
        return null;
    }
    /** A drowned's trident, the drowned rider's too: one purpose, so the two swap bodies without giving it up. */
    private static Gear seaTrident() {
        return new Gear(MonsterRoles.SEA_TRIDENT, EquipmentSlot.MAINHAND,
                () -> ItemText.lore(new ItemStack(Items.TRIDENT), MonsterRoles.TRIDENT_USAGE), MonsterRoles.TRIDENT_USAGE);
    }
    private static ItemStack piglinSword() {
        var sword = new ItemStack(Items.GOLDEN_SWORD);
        sword.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        return ItemText.lore(sword, "僵尸猪灵的金剑 · 不会损坏");
    }
    private static ItemStack horsemanSpear(String horseman) {
        var spear = new ItemStack(Items.IRON_SPEAR);
        spear.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        return ItemText.lore(spear, horseman + "的铁矛 · 不会损坏");
    }
    private static ItemStack horsemanHelmet() {
        var helmet = new ItemStack(Items.IRON_HELMET);
        helmet.set(DataComponents.UNBREAKABLE, Unit.INSTANCE);
        return ItemText.lore(helmet, "骷髅骑兵的铁头盔 · 不会损坏");
    }
    /** The selectable form of {@code role}: the one a sortie of it sets out as. */
    public static MonsterForm base(MonsterRole role) {
        for (var form : values()) if (form.role == role && form.base) return form;
        throw new IllegalStateException("No base form for " + role);
    }
    /** The selectable form of this form's role: a husk's is the zombie. */
    public MonsterForm baseForm() { return base(role); }

    // What the platform tells roles apart by, read off each role's forms (issue #188): a new role declares its base form
    // above, and its name, entity and landings follow from it.

    /** What players call {@code role}: its base form's name, e.g. 僵尸. */
    public static String label(MonsterRole role) { return base(role).label; }
    /** The names of the roles {@code which} admits, in declaration order, joined by {@code conjunction} (或, 和). */
    public static String labels(Predicate<MonsterRole> which, String conjunction) {
        return String.join(conjunction, MonsterRole.where(which).stream().map(MonsterForm::label).toList());
    }
    /** Fights with a bow: a skeleton-line form. Such a role reaches its quarry by sight, not only by walking. */
    public boolean archer() { return bowName != null; }
    /** The water form {@code role} rises as from under water (a zombie's drowned), or null when it never lands there. */
    public static MonsterForm seaborne(MonsterRole role) {
        var form = MonsterHabitat.sortie(base(role), UNDER_WATER);
        return form == base(role) ? null : form;
    }
    /** Whether {@code role} has a horseman to ride after a quarry on horseback over dry land. */
    public static boolean cavalry(MonsterRole role) {
        return MonsterHabitat.sortie(base(role), new MonsterHabitat.Site(false, false, true, true,
                MonsterHabitat.Travel.RIDING, java.util.Set.of())).mount() != null;
    }
    private static final MonsterHabitat.Site UNDER_WATER = new MonsterHabitat.Site(true, false, false, false,
            MonsterHabitat.Travel.AFOOT, java.util.Set.of());

    /** The form whose {@link #id()} is {@code id}, or null. */
    public static MonsterForm byId(String id) {
        for (var form : values()) if (form.id().equals(id)) return form;
        return null;
    }
    /** The rider whose {@link Squad} egg {@code stack} looks like, or null. */
    public static MonsterForm enlisting(ItemStack stack) {
        for (var form : values()) if (form.squad != null && stack.is(form.squad.egg())) return form;
        return null;
    }
    /** The species whose companion egg {@code stack} is, never a rider in its body; or null. */
    public static MonsterForm hatching(ItemStack stack) {
        for (var form : values()) if (form.egg != null && form.body == form && stack.is(form.egg)) return form;
        return null;
    }
}
