package dev.rushorrot.core.lobby.plan;

public enum ProblemKind {
    /** A required function has no binding at all; installing places its fallback when it has one. */
    MISSING,
    /** A binding count outside the function's range. */
    COUNT,
    /** A marker's tags do not parse. */
    MARKER,
    /** A bound block is missing or of the wrong type. */
    BLOCK,
    /** A point or model has nowhere safe to stand. */
    STANDING,
    /** An empty zone, overlapping zones, or a landing inside a zone it must avoid. */
    ZONE,
    /** Content outside the pack bounds, or bounds too large. */
    BOUNDS,
    /** Content that installing will strip. */
    SANITIZED,
    /** Too few display slots for a comfortable round. */
    CAPACITY,
    /** Two archive stands of one rank, or a rank beyond the number of stands (design 4.6). */
    RANK,
    /** Stands set so close that the plaques over their figures get in each other's way. */
    CROWDED,
    /** Stands with a block so low overhead that the plaque over the figure has to move ({@code PlaqueLayout#place}). */
    LOW_CEILING,
    /** A display slot no courtyard spot reaches, or a monster landing outside the courtyard (design 工坊标记说明 4). */
    OUT_OF_COURTYARD,
    /** An altar landing too far from every part of the altar (design 大厅包与工坊 祭坛落点). */
    FAR_FROM_ALTAR,
    /** A vault farther than {@link LobbyPlanValidator#LOCKER_REACH} from every locker (design 寄存柜 6). */
    FAR_FROM_LOCKER,
    /** An altar farther than {@link LobbyPlanValidator#TRADER_REACH} from every trader (design 流浪商人与绿宝石 6). */
    FAR_FROM_TRADER,
    /** Credit stands that do not match the credits: more people than stands, or stands for nobody. */
    CREDITS,
    /** A custom figure given to nobody, or given a player name no name service knows (design 自定义假人 6.3). */
    FIGURE
}
