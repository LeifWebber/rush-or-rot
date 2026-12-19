package dev.rushorrot.core.lobby.plan;

import static dev.rushorrot.core.lobby.plan.Binding.*;

import dev.rushorrot.core.round.MonsterRole;
import java.util.*;

/**
 * Every lobby function a pack can bind. A draft missing a required function cannot be published. A pack already
 * published without one still installs only if the function declares a {@link Fallback}, the stand-in placed for
 * it. A required function added later without one makes every older pack lacking it uninstallable: the podium, the
 * archive's stands and buttons and the mod author's stand were made required that way on purpose, so every lobby
 * shows the champion, the archive and the mod's author.
 */
public enum LobbyFunction {
    /** Standing in one of its zones or occupying one of its seats (issue #160) is being at the assembly. */
    ASSEMBLY("assembly", "集结区", Set.of(ZONE, SEAT), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    COURTYARD("courtyard", "怪物庭院", Set.of(ZONE), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    /** Standing on one of its pads or occupying one of its seats (issue #161, a bed of rebirth say) is being at the altar. */
    ALTAR_PAD("altar_pad", "复生祭坛", Set.of(ZONE, SEAT), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    ALTAR_LIGHT("altar_light", "祭坛光柱", Set.of(BLOCK), 0, 4, false, Fallback.NONE,
            new BlockRequirement("minecraft:tinted_glass", Map.of())),
    LANDING_CENTRAL("landing_central", "中央落点", Set.of(POINT), LandingRules.MIN_LANDINGS, 16, true, Fallback.NONE, null),
    LANDING_MONSTER("landing_monster", "庭院落点", Set.of(POINT), LandingRules.MIN_LANDINGS, 16, true, Fallback.NONE, null),
    /**
     * Where a monster summoned to revive lands. Required rather than borrowing the courtyard's landings, so that the
     * altar and the courtyard can stand apart: a defeated monster wants the courtyard, a totem holder the altar.
     */
    LANDING_ALTAR("landing_altar", "祭坛落点", Set.of(POINT), LandingRules.MIN_LANDINGS, 16, true, Fallback.NONE, null),
    /** Ordered by {@code (y, z, x)}; capacity is the number of slots. */
    DISPLAY_SLOT("display_slot", "追猎目标展位", Set.of(POINT), 1, 60, true, Fallback.NONE, null),
    RULES("rules", "规则", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.LECTERN, null),
    HISTORY("history", "战绩", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.LECTERN, null),
    /** A role booth: clicking it picks its {@link #monsterRole()}. */
    ROLE_ZOMBIE("role_zombie", "僵尸展位", MonsterRole.ZOMBIE),
    ROLE_SKELETON("role_skeleton", "骷髅展位", MonsterRole.SKELETON),
    ROLE_CREEPER("role_creeper", "苦力怕展位", MonsterRole.CREEPER),
    MERCHANT("merchant", "女巫商人", Set.of(MODEL, CLICK), 1, Integer.MAX_VALUE, true, Fallback.MODEL, null),
    /**
     * Where a monster holding a revival totem trades emeralds for revival supplies (design 流浪商人与绿宝石 6). Belongs beside the
     * altar rather than in the courtyard: kept within {@link LobbyPlanValidator#TRADER_REACH} of every altar, else a
     * reminder; a pack without one gets a stand-in beside the altar landing ({@link FallbackSites#trader}).
     */
    TRADER("trader", "流浪商人", Set.of(MODEL, CLICK), 1, Integer.MAX_VALUE, true, Fallback.ALTAR_MODEL, null),
    VAULT("vault", "试炼宝库", Set.of(BLOCK), 1, Integer.MAX_VALUE, true, Fallback.VAULT,
            new BlockRequirement("minecraft:vault", Map.of("ominous", "false"))),
    OMINOUS_VAULT("ominous_vault", "不祥宝库", Set.of(BLOCK), 1, Integer.MAX_VALUE, true, Fallback.VAULT,
            new BlockRequirement("minecraft:vault", Map.of("ominous", "true"))),
    /**
     * Where a monster stores the vault gear, sortie goods and keys it does not want to take on its next sortie (design
     * 寄存柜, 流浪商人与绿宝石 5). Kept within
     * {@link LobbyPlanValidator#LOCKER_REACH} of every vault, else a reminder.
     */
    LOCKER("locker", "寄存柜", Set.of(BLOCK), 1, Integer.MAX_VALUE, true, Fallback.ENDER_CHEST,
            new BlockRequirement("minecraft:ender_chest", Map.of())),
    PAGE_PREV("page_prev", "上一页", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.SIGN, null),
    PAGE_NEXT("page_next", "下一页", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.SIGN, null),
    /**
     * A sign block or tagged text display. Any sign kind qualifies, so there is no single
     * {@link BlockRequirement}; the platform checks the block is a sign.
     */
    STATUS("status", "状态牌", Set.of(TEXT), 0, 8, false, Fallback.NONE, null),
    /** Same block rule as {@link #STATUS}. */
    CREDITS("credits", "署名牌", Set.of(TEXT), 0, 8, false, Fallback.NONE, null),
    /**
     * Where the reigning champion's model stands, facing the point's yaw. Every podium shows the same champion; before
     * anyone has cleared, a dragon egg.
     */
    PODIUM("podium", "颁奖台", Set.of(POINT), 1, 4, true, Fallback.NONE, null),
    /**
     * A stand of the archive (档案区), facing the point's yaw. All stands together show one page for the whole camp, by
     * default the head of the fastest-clear board; at least {@code 3}, so a page always shows a round's first three.
     */
    ARCHIVE_SLOT("archive_slot", "档案展位", Set.of(POINT), 3, 60, true, Fallback.NONE, null),
    /** Turns the archive one round further back (from the board, to the latest round). */
    ARCHIVE_PREV("archive_prev", "档案上一轮", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    /** Turns the archive one round forward, and past the latest round back to the board. */
    ARCHIVE_NEXT("archive_next", "档案下一轮", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    /** Opens the list of settled rounds; picking one puts it on the archive's stands. */
    ARCHIVE_INDEX("archive_index", "档案目录", Set.of(CLICK), 1, Integer.MAX_VALUE, true, Fallback.NONE, null),
    /** Optional, unlike the rest of the archive. Same block rule as {@link #STATUS}: says what the archive's stands show. */
    ARCHIVE_TITLE("archive_title", "档案标题牌", Set.of(TEXT), 0, 8, false, Fallback.NONE, null),
    /**
     * Optional: where the pack's authors stand as figures, facing the point's yaw, filled in {@link CreditStands#order}
     * (design 作者展位 3.1). A stand beyond the authors stays empty.
     */
    AUTHOR_SLOT("author_slot", "作者展位", Set.of(POINT), 0, 8, false, Fallback.NONE, null),
    /** Like {@link #AUTHOR_SLOT}, for the co-authors. */
    COAUTHOR_SLOT("coauthor_slot", "共同作者展位", Set.of(POINT), 0, 32, false, Fallback.NONE, null),
    /**
     * Where the mod's own author ({@link CreditStands#MOD_AUTHOR}) stands, facing the point's yaw, whatever the pack
     * credits. Every stand shows them.
     */
    MOD_AUTHOR_SLOT("mod_author_slot", "模组作者展位", Set.of(POINT), 1, 4, true, Fallback.NONE, null),
    /**
     * Optional: a custom figure (design 自定义假人 3), facing the point's yaw: whoever the pack's {@link LobbyPlan#figure}
     * at the point names, with its own plaque and page. A point without one is a figure nobody was given to.
     */
    FIGURE_SLOT("figure_slot", "自定义假人", Set.of(POINT), 0, 16, false, Fallback.NONE, null);

    private static final Map<String, LobbyFunction> BY_ID = new HashMap<>();
    static { for (var f : values()) BY_ID.put(f.id, f); }

    private final String id, displayName;
    private final Set<Binding> bindings;
    private final int min, max;
    private final boolean required;
    private final Fallback fallback;
    private final BlockRequirement block;
    private final MonsterRole monsterRole;

    LobbyFunction(String id, String displayName, Set<Binding> bindings, int min, int max, boolean required,
                  Fallback fallback, BlockRequirement block) {
        this(id, displayName, bindings, min, max, required, fallback, block, null);
    }

    /** A role booth: a required model a monster clicks, its stand-in a model too. */
    LobbyFunction(String id, String displayName, MonsterRole monsterRole) {
        this(id, displayName, Set.of(MODEL, CLICK), 1, Integer.MAX_VALUE, true, Fallback.MODEL, null, monsterRole);
    }

    private LobbyFunction(String id, String displayName, Set<Binding> bindings, int min, int max, boolean required,
                          Fallback fallback, BlockRequirement block, MonsterRole monsterRole) {
        this.id = id; this.displayName = displayName; this.bindings = Collections.unmodifiableSet(EnumSet.copyOf(bindings));
        this.min = min; this.max = max; this.required = required; this.fallback = fallback; this.block = block;
        this.monsterRole = monsterRole;
    }

    public String id() { return id; }
    public String displayName() { return displayName; }
    public Set<Binding> bindings() { return bindings; }
    public int min() { return min; }
    /** {@link Integer#MAX_VALUE} means unbounded. */
    public int max() { return max; }
    public boolean required() { return required; }
    public Fallback fallback() { return fallback; }
    public Optional<BlockRequirement> block() { return Optional.ofNullable(block); }
    /** The role a role booth picks; empty for every other function. */
    public Optional<MonsterRole> monsterRole() { return Optional.ofNullable(monsterRole); }
    public static Optional<LobbyFunction> byId(String id) { return Optional.ofNullable(BY_ID.get(id)); }
}
