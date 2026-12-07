package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.Problem;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import dev.hardrush.notice.Notices;
import dev.hardrush.permission.HardRushPermissions;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;

/**
 * The publish book in a builder's hotbar slot 8 (design 9, 11.5), a {@link Toolkit#PUBLISH} tool whose look follows the
 * draft and who holds it ({@link HotbarBooks}). Once nothing blocks publishing, a workshop administrator holds a book
 * and quill: page 1 explains, then come the credits and the description ({@link PublishBookText#pages}), closing it
 * saves them ({@link Workshop#editPublishBook}) and signing it publishes under the title as the lobby's name
 * ({@link Workshop#signPublishBook}). Until then, and for other builders, it is a written book saying what it waits
 * for; while the draft publishes, every holder's book shows the progress. The {@link Checklist} names the problems.
 *
 * <p>The client opens a book and quill on its own, so what the book says is all the server can offer.
 */
final class PublishBook {
    static final String NAME = "发布书";
    private PublishBook() {}

    /** The publish book for {@code input}; {@code workshop} names the file a signature would write. */
    static ItemStack item(Workshop workshop, HotbarBooks.Input input) {
        var lore = new ArrayList<String>();
        return switch (input.form()) {
            case CHECKING -> {
                lore.add("验收通过后，工坊管理员签名即发布");
                yield written(NAME + "（检查中…）", lore);
            }
            case BLOCKED -> {
                lore.add("验收清单还有 " + blocking(input.problems()).size() + " 项挡着发布");
                lore.add("全部处理后，工坊管理员签名即发布");
                yield written(NAME + "：验收还没通过", lore);
            }
            case PUBLISHING -> {
                lore.add("完成后聊天栏会通知");
                yield written("发布中：" + input.progress(), lore);
            }
            case PASSED -> {
                lore.add("请工坊管理员签名发布");
                warnings(lore, input.problems());
                yield written(NAME + "：可以发布", lore);
            }
            case SIGNABLE -> {
                var draft = input.draft();
                lore.add("右键翻开：第 2 页起是署名，再往后是简介");
                lore.add("签名即发布，书名就是大厅名");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                var book = Toolkit.tool(new ItemStack(Items.WRITABLE_BOOK), Toolkit.PUBLISH, NAME + "：" + draft.name() + " · 签名即发布", lore);
                var pages = pages(draft, workshop.nextPublishFile(draft.id()).orElse(null), input.lastFailed());
                book.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(pages.stream().map(Filterable::passThrough).toList()));
                yield book;
            }
        };
    }

    /**
     * The publish book right-clicked: the book and quill is the client's to open, which it does right after this
     * packet, so what it shows is remembered ({@link Workshop#openedPublishBook}); a written one says what it waits for.
     */
    static void use(Workshop workshop, ServerPlayer player, ItemStack book) {
        if (book.is(Items.WRITABLE_BOOK)) { workshop.openedPublishBook(player); return; }
        var draft = workshop.buildingIn(player).orElse(null);
        if (draft == null) return;
        var input = HotbarBooks.input(workshop, draft.id(), HardRushPermissions.isWorkshopAdmin(player), HotbarBooks.Book.PUBLISH);
        Notices.hint(player, switch (input.form()) {
            case PUBLISHING -> Notices.key(draft.name()) + " 发布中：" + Notices.plain(input.progress()) + " · 完成后聊天栏会通知";
            case CHECKING -> "还在检查，稍等片刻";
            case BLOCKED -> "还有 " + Notices.key(blocking(input.problems()).size()) + " 项挡着发布 · 右键验收清单看看缺什么";
            case PASSED, SIGNABLE -> "可以发布 · 请工坊管理员签名发布";
        });
    }

    /**
     * The signable book's pages ({@link PublishBookText#pages}): this explanation, which is not read back, the credits
     * and the description. The explanation keeps to one page of {@link PublishBookText#PAGE_LINES} lines at worst
     * (a long name, a long file, a failed publish), so the name and the file are clipped to two lines each.
     */
    static List<String> pages(Draft draft, String nextFile, boolean lastFailed) {
        var intro = new ArrayList<String>();
        intro.add("【发布书】");
        intro.add(PublishBookText.clip("大厅名：" + draft.name(), 2));
        intro.add(PublishBookText.clip("发布为：" + (nextFile != null ? nextFile : draft.packId() == null ? "首次发布，生成新 id" : "新大厅，生成新 id"), 2));
        if (lastFailed) intro.add("上次发布失败，原因见聊天栏");
        intro.add("");
        intro.add("签名即发布");
        intro.add("书名就是大厅名");
        intro.add("填别的名字会改名");
        if (draft.name().length() > PublishBookText.SIGN_TITLE_LENGTH) intro.add("名字较长：签名填开头几个字即保持原名");
        return PublishBookText.pages(String.join("\n", intro), draft.credited(), draft.look().description());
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
