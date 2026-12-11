package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Stay;
import dev.rushorrot.core.round.TotemTrade;
import dev.rushorrot.notice.Notices;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The witch's totem trade as her shelf shows it to one buyer (issue #110): whether the native trade is struck out, and
 * the description under the totem saying why. Vanilla cannot take a struck-out trade, so a buyer who has not spent
 * enough, or who finds no idle totem, reads the reason instead of trying. Too few coins is left to vanilla: the
 * payment slots simply stay short.
 *
 * @param soldOut whether the native trade is shown out of stock
 * @param lore    description lines, in {@link Notices} markup
 */
record TotemShelf(boolean soldOut, List<String> lore) {
    TotemShelf {
        lore = List.copyOf(lore);
    }

    /**
     * What the shelf shows for {@code availability} while the witch holds {@code stock} totems; {@code stay} is how the
     * camp's altar is reached, which the last line names.
     */
    static TotemShelf of(TotemTrade.Availability availability, int stock, Stay stay) {
        Objects.requireNonNull(availability);
        var obstacles = availability.obstacles();
        var lore = new ArrayList<String>();
        if (obstacles.contains(TotemTrade.Obstacle.SPENT_SHORT)) lore.add(spentShort(availability.spentShort()));
        if (obstacles.contains(TotemTrade.Obstacle.OUT_OF_STOCK)) lore.add(NO_STOCK);
        if (lore.isEmpty()) lore.add(open(stock));
        lore.add(afterwards(stay));
        // Only coins are vanilla's to refuse; anything else the engine would refuse anyway, so it is never offered.
        boolean soldOut = obstacles.stream().anyMatch(obstacle -> obstacle != TotemTrade.Obstacle.NOT_ENOUGH_COINS);
        return new TotemShelf(soldOut, lore);
    }

    static String spentShort(int coins) { return "还需要在商店消费 " + Notices.key(coins) + " 币"; }

    static final String NO_STOCK = "女巫手上还没有复生图腾";

    static String open(int stock) { return "累计消费已达标 · 女巫手上有 " + Notices.key(stock) + " 个"; }

    static String afterwards(Stay stay) { return "换到后" + stay.onto("营地祭坛") + "复生"; }
}
