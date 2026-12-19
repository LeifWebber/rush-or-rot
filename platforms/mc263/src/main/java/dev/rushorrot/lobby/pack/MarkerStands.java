package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.ZoneShape;
import dev.rushorrot.core.lobby.workshop.FunctionGuide;
import dev.rushorrot.notice.ItemText;
import java.util.HashSet;
import java.util.Optional;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.phys.Vec3;

/**
 * Marker armor stands (design 4.1). Spawning and the toolbox item share one entity-data definition and the same vanilla
 * load path ({@link TypedEntityData#loadInto}, which {@code ArmorStandItem} also uses), so a marker looks and parses
 * the same however it got into the world.
 */
public final class MarkerStands {
    /** Every equipment slot, for take, replace and place: the head item is the marker's icon, not loot. */
    static final int ALL_SLOTS_DISABLED = 0xFFFFFF;

    private MarkerStands() {}

    public static ArmorStand spawn(ServerLevel level, MarkerSpec spec, double x, double y, double z, float yaw) {
        var stand = new ArmorStand(EntityTypes.ARMOR_STAND, level);
        stand.snapTo(x, y, z, yaw, 0);
        TypedEntityData.of(EntityTypes.ARMOR_STAND, data(spec)).loadInto(stand);
        // Armor stands render their body yaw; vanilla placement sets both through snapTo as well.
        stand.setYHeadRot(yaw);
        stand.setYBodyRot(yaw);
        level.addFreshEntity(stand);
        return stand;
    }

    /**
     * A click, block or text marker binding {@code target} (design 4.4 item 3): in the cell above when that is air, else
     * in the block's own cell. Either way {@link #target} resolves back to {@code target}.
     */
    public static ArmorStand spawnOn(ServerLevel level, MarkerSpec spec, net.minecraft.core.BlockPos target, float yaw) {
        var above = target.above();
        var cell = level.getBlockState(above).isAir() ? above : target;
        return spawn(level, spec, cell.getX() + .5, cell.getY(), cell.getZ() + .5, yaw);
    }

    /**
     * An armor stand item that vanilla places as this marker, describing what it is for and how to place it. It is drawn
     * as the marker's {@link #icon}, the item the placed stand wears, so the hotbar, the toolbox and the world show one
     * look; vanilla still places it as the armor stand it is.
     */
    public static ItemStack item(MarkerSpec spec) {
        var stack = new ItemStack(Items.ARMOR_STAND);
        stack.set(DataComponents.ENTITY_DATA, TypedEntityData.of(EntityTypes.ARMOR_STAND, data(spec)));
        stack.set(DataComponents.ITEM_MODEL, new ItemStack(icon(spec)).get(DataComponents.ITEM_MODEL));
        stack.set(DataComponents.ITEM_NAME, Component.literal(title(spec) + "标记"));
        return ItemText.lore(stack, FunctionGuide.lore(spec));
    }

    /** The marker a toolbox item places, when {@code stack} is one. */
    public static Optional<MarkerSpec> spec(ItemStack stack) {
        var data = stack.get(DataComponents.ENTITY_DATA);
        if (data == null || data.type() != EntityTypes.ARMOR_STAND) return Optional.empty();
        var tags = new HashSet<String>();
        for (var tag : data.copyTagWithoutId().getListOrEmpty("Tags")) tag.asString().ifPresent(tags::add);
        if (!tags.contains(MarkerTags.MARKER)) return Optional.empty();
        return MarkerTags.parseMarker(tags) instanceof MarkerTags.Ok ok ? Optional.of(ok.spec()) : Optional.empty();
    }

    /**
     * Where a marker item lands when used on a block, given the spot vanilla's {@code ArmorStandItem} picked
     * ({@code centre}, the bottom centre of the placing cell). A point or model marker set on a block's top face
     * follows the click to the block's centre, an edge or a corner ({@link Point#snapToHalfBlock}), so a booth can stand
     * in the middle of a 2×2 plinth; everything else (block-bound markers, zones, side faces, other items) keeps
     * {@code centre}. Vanilla then checks the stand's box there, so a spot between blocks needs all of them clear.
     */
    public static Vec3 placement(ItemStack stack, Direction face, Vec3 click, Vec3 centre) {
        if (face != Direction.UP) return centre;
        var spec = spec(stack).orElse(null);
        if (spec == null || !standing(spec.binding())) return centre;
        return new Vec3(Point.snapToHalfBlock(click.x), centre.y, Point.snapToHalfBlock(click.z));
    }

    /** Bindings that mark a spot to stand on rather than a block: these may sit between blocks. */
    public static boolean standing(Binding binding) { return binding == Binding.POINT || binding == Binding.MODEL; }

    /** A marker armor stand, whatever its other tags say. */
    public static boolean is(net.minecraft.world.entity.Entity entity) {
        return entity instanceof ArmorStand && entity.entityTags().contains(MarkerTags.MARKER);
    }

    /** The block a block, text or click marker binds (design 4.2): its own cell, or the one below when that is air. */
    public static net.minecraft.core.BlockPos target(ServerLevel level, net.minecraft.core.BlockPos marker) {
        return level.getBlockState(marker).isAir() ? marker.below() : marker;
    }

    /** {@code 【档案展位】}, and for a ranked archive stand its place: {@code 【档案展位】第 2 名}. */
    public static String name(MarkerSpec spec) {
        var name = "【" + spec.function().displayName() + "】";
        return spec.rank() == 0 ? name : name + "第 " + spec.rank() + " 名";
    }

    /**
     * What a marker is called on its name tag, its item and its toolbox button: {@link #name} and, for a function with
     * several forms, the form ({@link FunctionGuide#formLabel}): {@code 【集结区】席位}, {@code 【规则】}.
     */
    public static String title(MarkerSpec spec) { return name(spec) + FunctionGuide.formLabel(spec); }

    /**
     * What {@code stand}, a marker of {@code spec}, is called: its {@link #title}, and for a custom figure the title of
     * who it shows ({@link StandData}, design 自定义假人 6.1): {@code 【自定义假人】小叶}.
     */
    public static String title(ArmorStand stand, MarkerSpec spec) {
        if (spec.function() != LobbyFunction.FIGURE_SLOT) return title(spec);
        return title(spec) + Figure.title(StandData.of(stand).who());
    }

    /**
     * Gives {@code stand} the name and head item {@code spec} calls for, after its tags changed (a rank, design 4.6) or,
     * on a custom figure, after who it shows changed.
     */
    public static void restyle(ArmorStand stand, MarkerSpec spec) {
        stand.setCustomName(Component.literal(title(stand, spec)));
        stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(icon(spec)));
    }

    /**
     * {@link #restyle}s {@code stand} when its name or head is not what {@code spec} calls for now: a marker placed
     * before the look of its function or form changed. Called every tick, so a custom figure's name is only checked to
     * start as its function's: reading who it shows means copying its data, and whatever changes that restyles it.
     */
    public static void refresh(ArmorStand stand, MarkerSpec spec) {
        var name = stand.getCustomName();
        var title = title(spec);
        boolean named = name != null && (spec.function() == LobbyFunction.FIGURE_SLOT ? name.getString().startsWith(title) : name.getString().equals(title));
        if (!named || !stand.getItemBySlot(EquipmentSlot.HEAD).is(icon(spec))) restyle(stand, spec);
    }

    /** The marker's entity data without {@code id}; {@link TypedEntityData} carries the type separately. */
    static CompoundTag data(MarkerSpec spec) {
        var tag = new CompoundTag();
        tag.put("Small", ByteTag.ONE);
        tag.put("NoGravity", ByteTag.ONE);
        tag.put("NoBasePlate", ByteTag.ONE);
        tag.put("CustomNameVisible", ByteTag.ONE);
        tag.put("DisabledSlots", IntTag.valueOf(ALL_SLOTS_DISABLED));
        // Text components are stored as NBT since 1.21.5; a plain string is a plain text component.
        tag.put("CustomName", StringTag.valueOf(title(spec)));
        var tags = new ListTag();
        for (var t : MarkerTags.format(spec)) tags.add(StringTag.valueOf(t));
        tag.put("Tags", tags);
        var head = new CompoundTag();
        head.putString("id", BuiltInRegistries.ITEM.getKey(icon(spec)).toString());
        head.putInt("count", 1);
        var equipment = new CompoundTag();
        equipment.put("head", head);
        tag.put("equipment", equipment);
        return tag;
    }

    /**
     * The marker's look: its head item, its item's model and its toolbox button. A ranked archive stand's first three
     * places wear gold, iron and copper like medals. The forms of one function tell apart by shape: a zone is a carpet
     * when it floods a floor and stained glass when it is a box, a seat a bed, all in the function's {@link #colour};
     * a model is the spawn egg of the mob standing there, a click the function's own {@link #icon(LobbyFunction)}.
     */
    public static Item icon(MarkerSpec spec) {
        return switch (spec.rank()) {
            case 1 -> Items.GOLD_BLOCK;
            case 2 -> Items.IRON_BLOCK;
            case 3 -> Items.RAW_COPPER_BLOCK;
            default -> switch (spec.binding()) {
                case ZONE -> (spec.shape() == ZoneShape.FLOOD ? Items.CARPET : Items.STAINED_GLASS).pick(colour(spec.function()));
                case SEAT -> Items.BED.pick(colour(spec.function()));
                case MODEL -> mob(spec.function());
                case POINT, CLICK, BLOCK, TEXT -> icon(spec.function());
            };
        };
    }

    /**
     * The colour of a function a zone or a seat marks. The assembly is green like its boss bar; a new function taking
     * zones or seats fails here, not silently in the menus.
     */
    static DyeColor colour(LobbyFunction function) {
        return switch (function) {
            case ASSEMBLY -> DyeColor.GREEN;
            case COURTYARD -> DyeColor.BROWN;
            case ALTAR_PAD -> DyeColor.PURPLE;
            default -> throw new IllegalArgumentException(function.id() + " takes no zone or seat");
        };
    }

    /** The spawn egg of the mob a model marker shows. */
    static Item mob(LobbyFunction function) {
        return switch (function) {
            case ROLE_ZOMBIE -> Items.ZOMBIE_SPAWN_EGG;
            case ROLE_SKELETON -> Items.SKELETON_SPAWN_EGG;
            case ROLE_CREEPER -> Items.CREEPER_SPAWN_EGG;
            case MERCHANT -> Items.WITCH_SPAWN_EGG;
            case TRADER -> Items.WANDERING_TRADER_SPAWN_EGG;
            default -> throw new IllegalArgumentException(function.id() + " shows no model");
        };
    }

    /** The head item that tells builders the function at a glance; the toolbox's pages and the checklist show it too. */
    public static Item icon(LobbyFunction function) {
        return switch (function) {
            case ASSEMBLY -> Items.WOOL.green();
            case COURTYARD -> Items.ROTTEN_FLESH;
            case ALTAR_PAD -> Items.CRYING_OBSIDIAN;
            case ALTAR_LIGHT -> Items.TINTED_GLASS;
            case LANDING_CENTRAL -> Items.COMPASS;
            case LANDING_MONSTER -> Items.RECOVERY_COMPASS;
            case LANDING_ALTAR -> Items.LODESTONE;
            case DISPLAY_SLOT -> Items.ARMOR_STAND;
            case RULES -> Items.BOOK;
            case HISTORY -> Items.WRITABLE_BOOK;
            case ROLE_ZOMBIE -> Items.ZOMBIE_HEAD;
            case ROLE_SKELETON -> Items.SKELETON_SKULL;
            case ROLE_CREEPER -> Items.CREEPER_HEAD;
            case MERCHANT -> Items.POTION;
            case TRADER -> Items.EMERALD;
            case VAULT -> Items.TRIAL_KEY;
            case OMINOUS_VAULT -> Items.OMINOUS_TRIAL_KEY;
            case LOCKER -> Items.ENDER_CHEST;
            case PAGE_PREV -> Items.ARROW;
            case PAGE_NEXT -> Items.SPECTRAL_ARROW;
            case STATUS -> Items.OAK_SIGN;
            case CREDITS -> Items.NAME_TAG;
            case PODIUM -> Items.DRAGON_EGG;
            case ARCHIVE_SLOT -> Items.PLAYER_HEAD;
            case ARCHIVE_PREV -> Items.FEATHER;
            case ARCHIVE_NEXT -> Items.INK_SAC;
            case ARCHIVE_INDEX -> Items.BOOKSHELF;
            case ARCHIVE_TITLE -> Items.BIRCH_SIGN;
            // The author signed the book; the co-authors wrote pages of it (design 作者展位 4).
            case AUTHOR_SLOT -> Items.WRITTEN_BOOK;
            case COAUTHOR_SLOT -> Items.PAPER;
            // The mod is the enchantment every lobby is cast with.
            case MOD_AUTHOR_SLOT -> Items.ENCHANTED_BOOK;
            // A scarecrow: anybody at all, dressed as the builder likes. The armor stand is the display slot's.
            case FIGURE_SLOT -> Items.CARVED_PUMPKIN;
        };
    }
}
