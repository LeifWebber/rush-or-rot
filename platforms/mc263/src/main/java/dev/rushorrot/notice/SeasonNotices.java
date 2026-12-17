package dev.rushorrot.notice;

import dev.rushorrot.RulesVersion;
import dev.rushorrot.core.record.ModVersions;
import dev.rushorrot.core.record.SeasonEdition;
import dev.rushorrot.round.RoundSession;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;

/**
 * The two chat lines that tell a joining player the server opened a new season because the mod's rules changed
 * (docs/plan/赛季与版本升级.md, section 4). Like the dusk pact's lessons they open with a white "系统：", the rest gray;
 * the second line's "这里" opens the season's own section of the rules sheet.
 */
public final class SeasonNotices {
    /** The clickable word of the second line. */
    public static final String LINK = "这里";
    /** Vanilla's look of a web link in chat: an underlined colour of its own, here aqua. */
    public static final Style LINK_STYLE = Notices.BODY.withColor(ChatFormatting.AQUA).withUnderlined(true);

    private SeasonNotices() {}

    /** The lines told of {@code edition}'s season: its mod release and number, then a link to the rules it runs on. */
    public static List<Component> lines(SeasonEdition edition) {
        var opened = Notices.format("**系统：**「怪猎速通」模组已经升级到 v" + Notices.plain(ModVersions.release(edition.modVersion()))
                + "，自动开启第 " + edition.season() + " 赛季");
        var link = Component.literal(LINK).setStyle(LINK_STYLE
                .withClickEvent(new ClickEvent.OpenUrl(RulesVersion.url(edition.rulesVersion())))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("在浏览器打开：" + RulesVersion.SHEET_TEXT))));
        var rules = Component.empty().append(Notices.format("**系统：**该版本的模组规则可见")).append(link);
        return List.of(opened, rules);
    }

    /**
     * On {@code player}'s join: tells them of the latest season once, when the server opened it automatically and they
     * have not been told yet. The records are read and marked on the session's IO thread; while the session is not open,
     * or that fails, nothing is told or marked and the next join tries again. Completes on the main thread with whether
     * the lines were sent; a player who left in the meantime is not told.
     */
    public static CompletableFuture<Boolean> greet(RoundSession session, ServerPlayer player) {
        return session.records().claimSeasonNotice(player.getUUID()).handle((edition, error) -> {
            if (error != null || edition.isEmpty() || !present(player)) return false;
            for (var line : lines(edition.get())) player.sendSystemMessage(line);
            return true;
        });
    }

    private static boolean present(ServerPlayer player) {
        return player.connection != null && player.connection.isAcceptingMessages()
                && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player;
    }
}
