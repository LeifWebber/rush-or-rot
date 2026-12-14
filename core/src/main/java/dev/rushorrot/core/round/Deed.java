package dev.rushorrot.core.round;

import java.util.Map;
import java.util.Optional;

/**
 * One thing a participant did this round as a living human in the challenge worlds (本轮事迹,
 * docs/plan/复生补给解锁与商人对话.md 1.1); the wandering trader's revival supplies unlock by them
 * ({@link ShopOffer#unlockedBy}). Stored rounds name deeds by {@link #id}, never by ordinal.
 */
public enum Deed {
    // Native advancements, recorded when the life is awarded one (a life's advancements are revoked on every death).
    STONE_AGE("stoneAge", "石器时代", Kind.ADVANCEMENT),
    ACQUIRE_HARDWARE("acquireHardware", "来硬的", Kind.ADVANCEMENT),
    TAKE_AIM("takeAim", "瞄准目标", Kind.ADVANCEMENT),
    DIAMONDS("diamonds", "钻石！", Kind.ADVANCEMENT),
    THE_END("theEnd", "结束了？", Kind.ADVANCEMENT),
    /**
     * Any of seven nether advancements ({@link #forAdvancement}), mining obsidian, or a piglin barter. The shelf
     * deliberately never lists which.
     */
    NETHER_EXPLORED("netherExplored", "探索过下界", Kind.OTHER),
    /** An adult piglin took a gold ingot the human handed or threw it, golden armour or not. */
    PIGLIN_BARTER("piglinBarter", "和猪灵交易过", Kind.OTHER),
    /** The human dealt a blaze's killing blow, an arrow it shot included. */
    BLAZE_SLAIN("blazeSlain", "亲手击杀过烈焰人", Kind.OTHER),
    // Taken from a crafting result, or a villager's trade result; never found, looted or handed over.
    CRAFTED_IRON_PICKAXE("craftedIronPickaxe", "铁镐", Kind.CRAFTED),
    CRAFTED_IRON_HELMET("craftedIronHelmet", "铁头盔", Kind.CRAFTED),
    CRAFTED_IRON_CHESTPLATE("craftedIronChestplate", "铁胸甲", Kind.CRAFTED),
    CRAFTED_IRON_LEGGINGS("craftedIronLeggings", "铁护腿", Kind.CRAFTED),
    CRAFTED_IRON_BOOTS("craftedIronBoots", "铁靴子", Kind.CRAFTED),
    CRAFTED_DIAMOND_PICKAXE("craftedDiamondPickaxe", "钻石镐", Kind.CRAFTED),
    CRAFTED_DIAMOND_HELMET("craftedDiamondHelmet", "钻石头盔", Kind.CRAFTED),
    CRAFTED_DIAMOND_CHESTPLATE("craftedDiamondChestplate", "钻石胸甲", Kind.CRAFTED),
    CRAFTED_DIAMOND_LEGGINGS("craftedDiamondLeggings", "钻石护腿", Kind.CRAFTED),
    CRAFTED_DIAMOND_BOOTS("craftedDiamondBoots", "钻石靴子", Kind.CRAFTED),
    /** Stood in a piece of a stronghold; {@link Deeds#stronghold} says which one. */
    STRONGHOLD("stronghold", "到过要塞", Kind.PLACE),
    /** Stood in a piece of a nether fortress; {@link Deeds#fortress} says which one. */
    NETHER_FORTRESS("netherFortress", "到过下界要塞", Kind.PLACE);

    /**
     * How the deed is told: a native advancement by its vanilla title, an item crafted by the item's name; a place is
     * held as the structure's point in {@link Deeds}, never in its set of deeds.
     */
    public enum Kind { ADVANCEMENT, CRAFTED, PLACE, OTHER }

    /**
     * The native advancements that record a deed, by id (verified against the 26.3 data and its zh_cn titles): five
     * of their own, and seven nether ones that all count as {@link #NETHER_EXPLORED}.
     */
    private static final Map<String, Deed> ADVANCEMENTS = Map.ofEntries(
            Map.entry("minecraft:story/mine_stone", STONE_AGE),
            Map.entry("minecraft:story/smelt_iron", ACQUIRE_HARDWARE),
            Map.entry("minecraft:adventure/shoot_arrow", TAKE_AIM),
            Map.entry("minecraft:story/mine_diamond", DIAMONDS),
            Map.entry("minecraft:story/enter_the_end", THE_END),
            // 光辉岁月, 金光闪闪, 阴森的要塞, 热门景点, 见鬼去吧, 画船添足, 凋零山庄.
            Map.entry("minecraft:nether/find_bastion", NETHER_EXPLORED),
            Map.entry("minecraft:nether/distract_piglin", NETHER_EXPLORED),
            Map.entry("minecraft:nether/find_fortress", NETHER_EXPLORED),
            Map.entry("minecraft:nether/explore_nether", NETHER_EXPLORED),
            Map.entry("minecraft:nether/return_to_sender", NETHER_EXPLORED),
            Map.entry("minecraft:nether/ride_strider", NETHER_EXPLORED),
            Map.entry("minecraft:nether/summon_wither", NETHER_EXPLORED));

    private final String id;
    private final String title;
    private final Kind kind;

    Deed(String id, String title, Kind kind) { this.id = id; this.title = title; this.kind = kind; }

    public String id() { return id; }
    /** The advancement's vanilla title, the crafted item's name, or what the deed is. */
    public String title() { return title; }
    public Kind kind() { return kind; }
    /** Held as a structure's point in {@link Deeds} rather than in its set. */
    public boolean place() { return kind == Kind.PLACE; }

    /** The deed a completed native advancement records, if any. */
    public static Optional<Deed> forAdvancement(String advancement) { return Optional.ofNullable(ADVANCEMENTS.get(advancement)); }

    public static Deed fromId(String id) {
        for (var deed : values()) if (deed.id.equals(id)) return deed;
        throw new IllegalArgumentException("Unknown deed: " + id);
    }
}
