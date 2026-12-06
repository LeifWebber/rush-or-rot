package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.Problem;
import dev.hardrush.core.lobby.plan.PublishBlockers;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import dev.hardrush.permission.HardRushPermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;

/**
 * The book in a builder's hotbar slot 7 (design 9, 11.5), one {@link Toolkit#CHECKLIST} tool whose look follows the
 * draft and who holds it. While anything blocks publishing it is the {@link Checklist}: a written book naming the
 * problems. Once nothing does, a workshop administrator holds a book and quill: page 1 explains, page 2 is the
 * credits and pages 3 onwards the description, closing it saves them ({@link Workshop#editPublishBook}) and signing it
 * publishes under the title as the lobby's name ({@link Workshop#signPublishBook}). Other builders hold a written
 * book asking an administrator to sign. While the draft publishes, every holder's book shows the progress.
 *
 * <p>The client opens a book and quill on its own, so what the book says is all the server can offer: the item is
 * rebuilt only when what it reads changes ({@link Cache}), never every tick, since the signable book looks up the
 * pack library.
 */
final class PublishBook {
    /**
     * How much of the name the explanation page shows: vanilla's page holds 14 lines of about 12 Chinese characters,
     * and a name may have 64.
     */
    static final int NAME_SHOWN = 20;

    private PublishBook() {}

    /** Which book a holder gets. */
    enum Form { CHECKING, BLOCKED, PUBLISHING, SIGNABLE, PUBLISHABLE }

    /**
     * Everything one book reads: equal inputs make equal books. Fields a form does not show are null, so changes to
     * them do not rebuild it.
     */
    record Input(Form form, Draft draft, List<Problem> problems, String progress, boolean lastFailed) {}

    /** What the book of {@code draftId} reads for a holder who is ({@code admin}) or is not a workshop administrator. */
    static Input input(Workshop workshop, String draftId, boolean admin) {
        var draft = workshop.draft(draftId).orElse(null);
        var job = workshop.publishJob(draftId).orElse(null);
        if (job != null && !job.finished()) return new Input(Form.PUBLISHING, null, null, job.progress(), false);
        var result = workshop.checks().result(draftId).orElse(null);
        if (draft == null || result == null) return new Input(Form.CHECKING, null, null, null, false);
        if (!result.blocking().isEmpty()) return new Input(Form.BLOCKED, null, result.problems(), null, false);
        if (!admin) return new Input(Form.PUBLISHABLE, null, result.problems(), null, false);
        return new Input(Form.SIGNABLE, draft, result.problems(), null, job != null && job.stage() == PublishJob.Stage.FAILED);
    }

    /** The book for {@code input}; {@code workshop} names the file a signature would write. */
    static ItemStack item(Workshop workshop, Input input) {
        var lore = new ArrayList<String>();
        return switch (input.form()) {
            case CHECKING -> {
                lore.add(Checklist.USAGE);
                lore.add(Checklist.NEARBY);
                yield written("验收清单（检查中…）", lore);
            }
            case BLOCKED -> {
                var blocking = blocking(input.problems());
                lore.add(Checklist.USAGE);
                var labels = blocking.stream().map(PublishBlockers::label).distinct().toList();
                for (int i = 0; i < Math.min(Checklist.SHOWN_IN_LORE, labels.size()); i++) lore.add("· " + labels.get(i));
                if (labels.size() > Checklist.SHOWN_IN_LORE) lore.add("· …还有 " + (labels.size() - Checklist.SHOWN_IN_LORE) + " 种");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                yield written("验收清单：还有 " + blocking.size() + " 项挡着发布", lore);
            }
            case PUBLISHING -> {
                lore.add("完成后聊天栏会通知");
                yield written("发布中：" + input.progress(), lore);
            }
            case PUBLISHABLE -> {
                lore.add("请工坊管理员签名发布");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                yield written("验收清单：可以发布", lore);
            }
            case SIGNABLE -> {
                var draft = input.draft();
                lore.add("右键翻开：第 2 页署名，第 3 页起是简介");
                lore.add("签名即发布，书名就是大厅名");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                var book = Toolkit.tool(new ItemStack(Items.WRITABLE_BOOK), Toolkit.CHECKLIST, "发布书：" + draft.name() + " · 签名即发布", lore);
                var pages = pages(draft, workshop.nextPublishFile(draft.id()).orElse(null), input.lastFailed());
                book.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(pages.stream().map(Filterable::passThrough).toList()));
                yield book;
            }
        };
    }

    /**
     * The signable book's pages: the explanation (not read back), the credits, then the description cut at line
     * breaks into pages vanilla can carry.
     */
    static List<String> pages(Draft draft, String nextFile, boolean lastFailed) {
        var pages = new ArrayList<String>();
        var intro = new ArrayList<String>();
        intro.add("【发布书】");
        intro.add("大厅名：" + shortened(draft.name()));
        intro.add("发布为：" + (nextFile != null ? nextFile : draft.packId() == null ? "首次发布，生成新 id" : "新大厅，生成新 id"));
        if (lastFailed) intro.add("上次发布失败，原因见聊天栏");
        intro.add("");
        intro.add("签名即发布");
        intro.add("书名就是大厅名");
        intro.add("填别的名字会改名");
        if (draft.name().codePointCount(0, draft.name().length()) > PublishBookText.SIGN_TITLE_LENGTH)
            intro.add("名字较长：签名填开头几个字即保持原名");
        pages.add(String.join("\n", intro));
        // Page 2 is read back alone: whatever does not fit one page is left out (32 authors of 32 characters).
        pages.add(split(PublishBookText.authorsPage(draft.authors()), WritableBookContent.PAGE_EDIT_LENGTH).getFirst());
        pages.addAll(split(PublishBookText.descriptionPage(draft.description()), WritableBookContent.PAGE_EDIT_LENGTH));
        return pages.subList(0, Math.min(pages.size(), WritableBookContent.MAX_PAGES));
    }

    /**
     * {@code text} in pieces of at most {@code limit} UTF-16 characters (vanilla's page limit counts {@link String#length}),
     * broken at line breaks, which are dropped there: reading the pages back joins them with line breaks again. A
     * single line too long for a page is cut, never inside a surrogate pair.
     */
    static List<String> split(String text, int limit) {
        var out = new ArrayList<String>();
        var page = new StringBuilder();
        boolean empty = true;
        for (var line : text.split("\n", -1)) {
            if (!empty && page.length() + 1 + line.length() <= limit) { page.append('\n').append(line); continue; }
            if (!empty) { out.add(page.toString()); page.setLength(0); empty = true; }
            while (line.length() > limit) {
                int cut = Character.isHighSurrogate(line.charAt(limit - 1)) ? limit - 1 : limit;
                out.add(line.substring(0, cut));
                line = line.substring(cut);
            }
            page.append(line);
            empty = false;
        }
        out.add(page.toString());
        return out;
    }

    private static String shortened(String name) {
        return name.codePointCount(0, name.length()) <= NAME_SHOWN ? name : name.substring(0, name.offsetByCodePoints(0, NAME_SHOWN)) + "…";
    }

    private static List<Problem> blocking(List<Problem> problems) {
        return problems.stream().filter(p -> p.severity() == Severity.ERROR).toList();
    }

    private static void warnings(List<String> lore, List<Problem> problems) {
        long warnings = problems.stream().filter(p -> p.severity() != Severity.ERROR).count();
        if (warnings > 0) lore.add("另有 " + warnings + " 条提醒，不影响发布");
    }

    private static ItemStack written(String name, List<String> lore) {
        return Toolkit.tool(new ItemStack(Items.WRITTEN_BOOK), Toolkit.CHECKLIST, name, lore);
    }

    /** The books of every draft, by draft and by whether the holder is an administrator; each rebuilt when its input changes. */
    static final class Cache {
        private record Key(String draftId, boolean admin) {}
        private record Entry(Input input, ItemStack item) {}
        private final Map<Key, Entry> entries = new HashMap<>();

        /** The book {@code holder} should carry in {@code draftId}; do not modify it. */
        ItemStack get(Workshop workshop, String draftId, ServerPlayer holder) {
            var key = new Key(draftId, HardRushPermissions.isWorkshopAdmin(holder));
            var input = input(workshop, draftId, key.admin());
            var entry = entries.get(key);
            if (entry == null || !entry.input().equals(input)) {
                entry = new Entry(input, item(workshop, input));
                entries.put(key, entry);
            }
            return entry.item();
        }

        void forget(String draftId) { entries.keySet().removeIf(key -> key.draftId().equals(draftId)); }
    }
}
