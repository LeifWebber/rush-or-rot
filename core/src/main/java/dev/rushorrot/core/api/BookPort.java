package dev.rushorrot.core.api;

import dev.rushorrot.core.book.BookPage;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** A failed/full-inventory delivery leaves the persistent claim pending. */
public interface BookPort {
    /** The most pages a round report has. */
    int MAX_PAGES = 4;

    /**
     * One round's report as composed for one reader.
     *
     * @param sequence the round's number, which orders reports: a later round's report supersedes an earlier one
     * @param edition  the round's record revision the report was composed from; a later edition supersedes an earlier one
     */
    record Book(UUID roundId, long sequence, int edition, String title, String author, List<BookPage> pages) {
        public Book {
            Objects.requireNonNull(roundId, "roundId");
            Objects.requireNonNull(title, "title");
            Objects.requireNonNull(author, "author");
            pages = List.copyOf(pages);
            if (sequence < 1 || edition < 1 || title.isBlank() || author.isBlank() || pages.isEmpty() || pages.size() > MAX_PAGES) {
                throw new IllegalArgumentException("Invalid history book");
            }
        }
    }

    /**
     * How the copy reaches the player. Each player keeps only the newest {@link #AUTOMATIC} copy: delivering one takes
     * every other automatic copy out of the same inventory. A {@link #MANUAL} copy, claimed at the record desk, stays.
     */
    enum Copy { AUTOMATIC, MANUAL }

    enum Delivery { DELIVERED, INVENTORY_FULL, OFFLINE }

    /** Must not overwrite an inventory item, drop the book, or mark an undelivered claim consumed. */
    CompletionStage<OperationResult<Delivery>> deliver(OperationTag tag, UUID playerId, Book book, Copy copy);
}
