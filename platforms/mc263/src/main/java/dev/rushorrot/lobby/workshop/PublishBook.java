package dev.rushorrot.lobby.workshop;

import dev.rushorrot.core.lobby.plan.Problem;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.permission.RushOrRotPermissions;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The publish book in a builder's hotbar slot 8 (design 9, 11.5, 11.8), a {@link Toolkit#PUBLISH} tool whose look
 * follows the draft and who holds it ({@link HotbarBooks}). Once nothing blocks publishing, a workshop administrator's
 * looks like a book and quill, and right-clicking it opens the lobby info dialog with its publish button
 * ({@link LobbyInfoDialog}). Until then, and for other builders, it is a written book saying what it waits for; while
 * the draft publishes, every holder's book shows the progress. The {@link Checklist} names the problems.
 *
 * <p>It only looks like a book and quill: a real one is opened by the client on its own, as an editor whose every
 * word the player can change.
 */
final class PublishBook {
    static final String NAME = "发布书";
    private PublishBook() {}

    /** The publish book for {@code input}. */
    static ItemStack item(HotbarBooks.Input input) {
        var lore = new ArrayList<String>();
        return switch (input.form()) {
            case CHECKING -> {
                lore.add("验收通过后，工坊管理员右键它发布");
                yield written(NAME + "（检查中…）", lore);
            }
            case BLOCKED -> {
                lore.add("验收清单还有 " + blocking(input.problems()).size() + " 项挡着发布");
                lore.add("全部处理后，工坊管理员右键它发布");
                yield written(NAME + "：验收还没通过", lore);
            }
            case PUBLISHING -> {
                lore.add("完成后聊天栏会通知");
                yield written("发布中：" + input.progress(), lore);
            }
            case PASSED -> {
                lore.add("请工坊管理员发布");
                warnings(lore, input.problems());
                yield written(NAME + "：可以发布", lore);
            }
            case SIGNABLE -> {
                lore.add("右键打开：改名字、图标、署名和简介");
                lore.add("都填好后点里面的“发布”");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                // A written book, so the client opens nothing by itself; only its model is the book and quill's.
                var book = written(NAME + "：" + input.name() + " · 右键发布", lore);
                book.set(DataComponents.ITEM_MODEL, Items.WRITABLE_BOOK.components().get(DataComponents.ITEM_MODEL));
                yield book;
            }
        };
    }

    /**
     * The publish book right-clicked: an administrator's, once nothing blocks publishing, opens the lobby info dialog
     * with its publish button; any other says what it waits for.
     */
    static void use(Workshop workshop, ServerPlayer player) {
        var draft = workshop.buildingIn(player).orElse(null);
        if (draft == null) return;
        var input = HotbarBooks.input(workshop, draft.id(), RushOrRotPermissions.isWorkshopAdmin(player), HotbarBooks.Book.PUBLISH);
        if (input.form() == HotbarBooks.Form.SIGNABLE) { LobbyInfoDialog.open(workshop, player, draft.id(), false); return; }
        Notices.hint(player, switch (input.form()) {
            case PUBLISHING -> Notices.key(draft.name()) + " 发布中：" + Notices.plain(input.progress()) + " · 完成后聊天栏会通知";
            case CHECKING -> "还在检查，稍等片刻";
            case BLOCKED -> "还有 " + Notices.key(blocking(input.problems()).size()) + " 项挡着发布 · 右键验收清单看看缺什么";
            case PASSED, SIGNABLE -> "可以发布 · 请工坊管理员发布";
        });
    }

    static List<Problem> blocking(List<Problem> problems) {
        return problems.stream().filter(p -> p.severity() == Severity.ERROR).toList();
    }

    static void warnings(List<String> lore, List<Problem> problems) {
        long warnings = problems.stream().filter(p -> p.severity() != Severity.ERROR).count();
        if (warnings > 0) lore.add("另有 " + warnings + " 条提醒，不影响发布");
    }

    private static ItemStack written(String name, List<String> lore) {
        return Toolkit.tool(new ItemStack(Items.WRITTEN_BOOK), Toolkit.PUBLISH, name, lore);
    }
}
