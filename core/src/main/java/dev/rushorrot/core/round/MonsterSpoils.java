package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;

/**
 * What a monster's slain body leaves for its worth (issue #106): the one reward table, apart from the native loot the
 * platform rolls. Experience and the signed book follow worth's whole level; iron only exists in rounds whose rules
 * {@linkplain MonsterWorth#spoilsEnabled enable spoils}.
 *
 * <p>The body leaves nothing for brewing. Brewing materials were dropped from this table: a brewing stand and its fuel
 * both need blaze rods, which the table must never leave (eyes of ender), so a run could almost never use them and
 * they only filled the humans' inventories. Potions belong to a future witch role's own drops, not to this table.
 */
public final class MonsterSpoils {
    public record Spoils(int experience, int bookLevel, int ironIngots) {
        public Spoils {
            if (experience < 0 || bookLevel < 0 || ironIngots < 0) throw new IllegalArgumentException("Invalid spoils");
        }
    }

    private MonsterSpoils() {}

    /** Experience the slain body sprays: a fixed amount per whole level. */
    public static int experience(RulesConfig rules, int milliLevels) {
        return Math.multiplyExact(MonsterWorth.level(milliLevels), MonsterWorth.amount(rules, MonsterWorth.XP_PER_LEVEL));
    }

    /** Enchanting level of the slain monster's book, or 0 when its worth is below the book threshold. */
    public static int bookLevel(RulesConfig rules, int milliLevels) {
        int level = MonsterWorth.level(milliLevels);
        return level < MonsterWorth.amount(rules, MonsterWorth.BOOK_MIN_LEVEL) ? 0 : level;
    }

    /** Iron ingots the body leaves: one per {@code worth.levelsPerIron} whole levels, none unless spoils are enabled. */
    public static int ironIngots(RulesConfig rules, int milliLevels) {
        if (!MonsterWorth.spoilsEnabled(rules)) return 0;
        return MonsterWorth.level(milliLevels) / MonsterWorth.amount(rules, MonsterWorth.LEVELS_PER_IRON);
    }

    /** Everything the body leaves at {@code milliLevels}; the table has no chance in it. */
    public static Spoils of(RulesConfig rules, int milliLevels) {
        return new Spoils(experience(rules, milliLevels), bookLevel(rules, milliLevels), ironIngots(rules, milliLevels));
    }
}
