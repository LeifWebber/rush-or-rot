package dev.hardrush.lobby;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.lobby.RuleBookText;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.notice.Notices;
import java.util.ArrayList;
import java.util.regex.Pattern;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WrittenBookContent;

/** The rule lectern opens a book, as a lectern would; the book never enters the inventory ({@link dev.hardrush.book.BookReader#show}). */
public final class RuleBook {
    private static final Pattern KEY = Pattern.compile("\\{key:([a-zA-Z.]+)}");
    private RuleBook() {}

    public static void open(ServerPlayer player, RulesConfig rules) {
        if (player.connection == null) return;
        var pages = new ArrayList<Filterable<Component>>();
        var server = player.level().getServer();
        var assembly = LobbyWorld.stay(server, LobbyFunction.ASSEMBLY);
        var altar = LobbyWorld.stay(server, LobbyFunction.ALTAR_PAD);
        for (var page : RuleBookText.pages(rules, assembly, altar)) pages.add(Filterable.passThrough(page(page)));
        var book = new ItemStack(Items.WRITTEN_BOOK);
        book.set(DataComponents.WRITTEN_BOOK_CONTENT, new WrittenBookContent(Filterable.passThrough(RuleBookText.TITLE), "HardRush", 0, pages, true));
        dev.hardrush.book.BookReader.show(player, book);
    }

    /** Plain text, with each {@code {key:…}} shown as the reader's own binding and the totem's name in its gold. */
    static Component page(String text) {
        MutableComponent out = Component.empty();
        var matcher = KEY.matcher(text);
        int last = 0;
        while (matcher.find()) {
            out.append(Notices.styled(text.substring(last, matcher.start()), Style.EMPTY));
            out.append(Component.keybind(matcher.group(1)));
            last = matcher.end();
        }
        out.append(Notices.styled(text.substring(last), Style.EMPTY));
        return out;
    }
}
