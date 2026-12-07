package dev.hardrush.lobby.workshop;

import dev.hardrush.core.lobby.plan.Problem;
import dev.hardrush.permission.HardRushPermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * The two books in a builder's hotbar whose look follows the draft and who holds it: the {@link Checklist} (slot 7)
 * and the {@link PublishBook} (slot 8). Each is rebuilt only when what it reads changes ({@link Cache}), never every
 * tick, since the signable publish book looks up the pack library.
 */
final class HotbarBooks {
    private HotbarBooks() {}

    enum Book { CHECKLIST, PUBLISH }

    /**
     * What a book shows. {@code CHECKING}: no result yet. {@code BLOCKED}: problems block publishing. {@code PASSED}:
     * nothing does, and the holder cannot sign (or it is the checklist). {@code SIGNABLE}: the administrator's publish
     * book once nothing blocks. {@code PUBLISHING}: the publish book while the draft publishes.
     */
    enum Form { CHECKING, BLOCKED, PASSED, SIGNABLE, PUBLISHING }

    /**
     * Everything one book reads: equal inputs make equal books. Fields a form does not show are null or false, so
     * changes to them do not rebuild it.
     */
    record Input(Book book, Form form, Draft draft, List<Problem> problems, String progress, boolean lastFailed, boolean admin) {}

    /** What {@code book} of {@code draftId} reads for a holder who is ({@code admin}) or is not a workshop administrator. */
    static Input input(Workshop workshop, String draftId, boolean admin, Book book) {
        var draft = workshop.draft(draftId).orElse(null);
        var job = workshop.publishJob(draftId).orElse(null);
        if (book == Book.PUBLISH && job != null && !job.finished()) return new Input(book, Form.PUBLISHING, null, null, job.progress(), false, false);
        var result = workshop.checks().result(draftId).orElse(null);
        if (draft == null || result == null) return new Input(book, Form.CHECKING, null, null, null, false, false);
        if (!result.blocking().isEmpty()) return new Input(book, Form.BLOCKED, null, result.problems(), null, false, false);
        if (book == Book.PUBLISH && admin)
            return new Input(book, Form.SIGNABLE, draft, result.problems(), null, job != null && job.stage() == PublishJob.Stage.FAILED, true);
        return new Input(book, Form.PASSED, null, result.problems(), null, false, admin);
    }

    static ItemStack item(Workshop workshop, Input input) {
        return input.book() == Book.CHECKLIST ? Checklist.item(input) : PublishBook.item(workshop, input);
    }

    /** The books of every draft, by draft, by whether the holder is an administrator and by book. */
    static final class Cache {
        private record Key(String draftId, boolean admin, Book book) {}
        private record Entry(Input input, ItemStack item) {}
        private final Map<Key, Entry> entries = new HashMap<>();

        /** The {@code book} {@code holder} should carry in {@code draftId}; do not modify it. */
        ItemStack get(Workshop workshop, String draftId, ServerPlayer holder, Book book) {
            var key = new Key(draftId, HardRushPermissions.isWorkshopAdmin(holder), book);
            var input = input(workshop, draftId, key.admin(), book);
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
