package dev.rushorrot.core.round;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What a monster box lets out (docs/plan/怪物盲盒.md §4). Every soulcatcher tier shares its draws among groups, and a
 * group shares its part among its results. A higher tier moves the draws towards the groups it unlocks; a lower one
 * still reaches a little above itself. Weights are whole units of {@link #TOTAL} per tier.
 */
public final class MonsterBoxPool {
    /** Soulcatcher tiers: common, uncommon, rare, epic. */
    public static final int TIERS = 4;
    /** Every tier's weights add up to this. */
    public static final int TOTAL = 30_000;
    /** Percent of the box's companions that come out holding a totem of undying, among those shown holding it. */
    public static final int TOTEM_PERCENT = 10;

    /** Result groups: the soulcatcher tier each belongs to, and each tier's share in units of {@link #TOTAL}. */
    public enum Group {
        ZOMBIES(0, 20_100, 11_100, 5_100, 2_100),
        SKELETONS_AND_SPIDERS(1, 6_000, 10_500, 7_500, 4_500),
        RARE(2, 1_500, 5_100, 10_500, 9_000),
        EPIC(3, 0, 900, 4_500, 11_100),
        BOSS_WARDEN(3, 0, 0, 0, 600),
        BOSS_WITHER(3, 0, 0, 0, 300),
        /** Turns on whoever opened the box; the same at every tier, so no upgrade buys safety. */
        BACKFIRE(0, 900, 900, 900, 900),
        NOVELTY(0, 1_500, 1_500, 1_500, 1_500);

        private final int tier;
        private final int[] shares;
        Group(int tier, int... shares) { this.tier = tier; this.shares = shares; }
    }

    /** How loudly a result is announced; see {@link Result#fanfare}. */
    public enum Fanfare { NONE, NOTABLE, JACKPOT, BACKFIRE }

    /** One draw: the creature, or for a jockey the rider and its mount, as the platform builds it. */
    public enum Result {
        ZOMBIE(Group.ZOMBIES, 28, "僵尸"), BABY_ZOMBIE(Group.ZOMBIES, 18, "幼年僵尸"), HUSK(Group.ZOMBIES, 12, "尸壳"),
        DROWNED(Group.ZOMBIES, 10, "溺尸"), ZOMBIE_VILLAGER(Group.ZOMBIES, 10, "僵尸村民"),
        ZOMBIE_HORSEMAN(Group.ZOMBIES, 12, "僵尸骑兵"), CHICKEN_JOCKEY(Group.ZOMBIES, 10, "鸡骑士"),
        SKELETON(Group.SKELETONS_AND_SPIDERS, 18, "骷髅"), SPIDER(Group.SKELETONS_AND_SPIDERS, 14, "蜘蛛"),
        STRAY(Group.SKELETONS_AND_SPIDERS, 8, "流浪者"), BOGGED(Group.SKELETONS_AND_SPIDERS, 8, "沼骸"),
        PARCHED(Group.SKELETONS_AND_SPIDERS, 8, "焦骸"), CAVE_SPIDER(Group.SKELETONS_AND_SPIDERS, 13, "洞穴蜘蛛"),
        SLIME(Group.SKELETONS_AND_SPIDERS, 10, "史莱姆"), MAGMA_CUBE(Group.SKELETONS_AND_SPIDERS, 10, "岩浆怪"),
        SPIDER_JOCKEY(Group.SKELETONS_AND_SPIDERS, 11, "蜘蛛骑士"),
        CREEPER(Group.RARE, 20, "苦力怕"), WITCH(Group.RARE, 17, "女巫"), PILLAGER(Group.RARE, 16, "掠夺者"),
        VINDICATOR(Group.RARE, 16, "卫道士"), WITHER_SKELETON(Group.RARE, 16, "凋灵骷髅"), BLAZE(Group.RARE, 15, "烈焰人"),
        EVOKER(Group.EPIC, 25, "唤魔者"), BREEZE(Group.EPIC, 25, "旋风人"), PIGLIN_BRUTE(Group.EPIC, 20, "猪灵蛮兵"),
        RAVAGER(Group.EPIC, 15, "劫掠兽"), CHARGED_CREEPER(Group.EPIC, 15, "闪电苦力怕"),
        WARDEN(Group.BOSS_WARDEN, 100, "监守者"), WITHER(Group.BOSS_WITHER, 100, "凋灵"),
        IRON_GOLEM(Group.BACKFIRE, 100, "铁傀儡"),
        CHICKEN(Group.NOVELTY, 25, "鸡"), PIG(Group.NOVELTY, 25, "猪"), BABY_RABBIT(Group.NOVELTY, 20, "幼年兔子"),
        VILLAGER(Group.NOVELTY, 15, "村民"), BABY_VILLAGER(Group.NOVELTY, 15, "幼年村民");

        private final Group group;
        /** Percent of its group's share. */
        private final int percent;
        private final String title;
        Result(Group group, int percent, String title) { this.group = group; this.percent = percent; this.title = title; }

        public Group group() { return group; }
        /** The name the owner is told when it comes out. */
        public String title() { return title; }
        public boolean boss() { return group == Group.BOSS_WITHER || group == Group.BOSS_WARDEN; }
        /** Comes out as its owner's companion; a backfire comes out wild and after its owner. */
        public boolean companion() { return group != Group.BACKFIRE; }

        /**
         * How a soulcatcher of {@code tier} announces this result. A jackpot is a boss, a charged creeper or a group
         * two tiers above the bag; notable is the group one tier above, or the epic group from an epic bag. Measured
         * against the bag, so an epic one does not ring for most of what it lets out.
         */
        public Fanfare fanfare(int tier) {
            if (group == Group.BACKFIRE) return Fanfare.BACKFIRE;
            if (group == Group.NOVELTY) return Fanfare.NONE;
            int above = group.tier - clamp(tier);
            if (boss() || this == CHARGED_CREEPER || above >= 2) return Fanfare.JACKPOT;
            return above == 1 || group == Group.EPIC ? Fanfare.NOTABLE : Fanfare.NONE;
        }
    }

    private static final List<Map<Result, Integer>> WEIGHTS = weights();

    private MonsterBoxPool() {}

    private static List<Map<Result, Integer>> weights() {
        var tiers = new ArrayList<Map<Result, Integer>>(TIERS);
        for (int tier = 0; tier < TIERS; tier++) {
            var weights = new EnumMap<Result, Integer>(Result.class);
            for (var result : Result.values()) {
                int share = result.group.shares[tier];
                if (share * result.percent % 100 != 0) throw new IllegalStateException("Inexact box weight: " + result);
                if (share > 0) weights.put(result, share * result.percent / 100);
            }
            int sum = weights.values().stream().mapToInt(Integer::intValue).sum();
            if (sum != TOTAL) throw new IllegalStateException("Box tier " + tier + " weighs " + sum);
            tiers.add(Collections.unmodifiableMap(weights));
        }
        return List.copyOf(tiers);
    }

    /** The weight of every result {@code tier} can draw, in units of {@link #TOTAL}. */
    public static Map<Result, Integer> weights(int tier) { return WEIGHTS.get(clamp(tier)); }

    /**
     * The result of {@code roll}, a uniform draw in {@code [0, TOTAL)}, for a soulcatcher of {@code tier} (higher
     * tiers count as epic). Results are walked in declaration order.
     */
    public static Result draw(int tier, int roll) {
        if (roll < 0 || roll >= TOTAL) throw new IllegalArgumentException("Roll out of range: " + roll);
        int left = roll;
        for (var entry : WEIGHTS.get(clamp(tier)).entrySet()) {
            if (left < entry.getValue()) return entry.getKey();
            left -= entry.getValue();
        }
        throw new IllegalStateException("Box weights do not cover " + roll);
    }

    private static int clamp(int tier) {
        if (tier < 0) throw new IllegalArgumentException("Negative soulcatcher tier");
        return Math.min(tier, TIERS - 1);
    }
}
