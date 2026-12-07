package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.Problem;
import dev.hardrush.core.lobby.plan.PublishBlockers;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.permission.HardRushPermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The book in a builder's hotbar slot 7 (design 9, 11.5), one {@link Toolkit#CHECKLIST} tool whose look follows the
 * draft and who holds it. While anything blocks publishing it is the {@link Checklist}: a written book naming the
 * problems. Once nothing does, a workshop administrator holds the publish book, which looks like a book and quill and
 * opens the lobby info dialog with its publish button ({@link LobbyInfoDialog}). Other builders hold a written book
 * asking an administrator to publish. While the draft publishes, every holder's book shows the progress.
 *
 * <p>The publish book only looks like a book and quill: a real one is opened by the client on its own, as an editor
 * whose every word the player can change. The item is rebuilt only when what it reads changes ({@link Cache}), never
 * every tick.
 */
final class PublishBook {
    private PublishBook() {}

    /** Which book a holder gets. */
    enum Form { CHECKING, BLOCKED, PUBLISHING, SIGNABLE, PUBLISHABLE }

    /**
     * Everything one book reads: equal inputs make equal books. Fields a form does not show are null, so changes to
     * them do not rebuild it.
     */
    record Input(Form form, String name, List<Problem> problems, String progress) {}

    /** What the book of {@code draftId} reads for a holder who is ({@code admin}) or is not a workshop administrator. */
    static Input input(Workshop workshop, String draftId, boolean admin) {
        var draft = workshop.draft(draftId).orElse(null);
        var job = workshop.publishJob(draftId).orElse(null);
        if (job != null && !job.finished()) return new Input(Form.PUBLISHING, null, null, job.progress());
        var result = workshop.checks().result(draftId).orElse(null);
        if (draft == null || result == null) return new Input(Form.CHECKING, null, null, null);
        if (!result.blocking().isEmpty()) return new Input(Form.BLOCKED, null, result.problems(), null);
        if (!admin) return new Input(Form.PUBLISHABLE, null, result.problems(), null);
        return new Input(Form.SIGNABLE, draft.name(), result.problems(), null);
    }

    /** The book for {@code input}. */
    static ItemStack item(Input input) {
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
                lore.add("请工坊管理员发布");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                yield written("验收清单：可以发布", lore);
            }
            case SIGNABLE -> {
                lore.add("右键打开：改名字、图标、署名和简介");
                lore.add("都填好后点里面的“发布”");
                warnings(lore, input.problems());
                lore.add(Checklist.NEARBY);
                // A written book, so the client opens nothing by itself; only its model is the book and quill's.
                var book = written("发布书：" + input.name() + " · 右键发布", lore);
                book.set(DataComponents.ITEM_MODEL, Items.WRITABLE_BOOK.components().get(DataComponents.ITEM_MODEL));
                yield book;
            }
        };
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
                entry = new Entry(input, item(input));
                entries.put(key, entry);
            }
            return entry.item();
        }

        void forget(String draftId) { entries.keySet().removeIf(key -> key.draftId().equals(draftId)); }
    }
}
