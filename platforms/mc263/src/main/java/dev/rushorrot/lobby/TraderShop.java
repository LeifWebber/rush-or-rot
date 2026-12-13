package dev.rushorrot.lobby;

import dev.rushorrot.notice.Notices;
import net.minecraft.server.level.ServerPlayer;

/**
 * The wandering trader's shop, opened by right-clicking a {@link dev.rushorrot.core.lobby.plan.LobbyFunction#TRADER}
 * model after {@link LobbyRuntime}'s courtyard checks. A placeholder for now: the shop is implemented in a later
 * commit (docs/plan/流浪商人与绿宝石.md 第 2 节).
 */
public final class TraderShop {
    private TraderShop() {}

    public static void open(ServerPlayer player) {
        Notices.hint(player, "流浪商人：货还在路上，过会儿再来");
    }
}
