package dev.hardrush.lobby;

import dev.hardrush.core.round.TotemTrade;
import dev.hardrush.notice.Notices;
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

    /** What the shelf shows for {@code availability} while the witch holds {@code stock} totems. */
    static TotemShelf of(TotemTrade.Availability availability, int stock) {
        Objects.requireNonNull(availability);
        var obstacles = availability.obstacles();
        var lore = new ArrayList<String>();
        if (obstacles.contains(TotemTrade.Obstacle.SPENT_SHORT)) lore.add(spentShort(availability.spentShort()));
        if (obstacles.contains(TotemTrade.Obstacle.OUT_OF_STOCK)) lore.add(NONE_IDLE);
        if (lore.isEmpty()) lore.add(open(stock));
        lore.add(AFTERWARDS);
        // Only coins are vanilla's to refuse; anything else the engine would refuse anyway, so it is never offered.
        boolean soldOut = obstacles.stream().anyMatch(obstacle -> obstacle != TotemTrade.Obstacle.NOT_ENOUGH_COINS);
        return new TotemShelf(soldOut, lore);
    }

    static String spentShort(int coins) { return "还需要在商店消费 " + Notices.key(coins) + " 币"; }

    static final String NONE_IDLE = "场上还没有闲置的图腾";

    static String open(int stock) { return "累计消费已达标 · 女巫手上有 " + Notices.key(stock) + " 个"; }

    static final String AFTERWARDS = "换到后站上营地祭坛的金块复生";
}
