package dev.hardrush.core.lobby.workshop;

import dev.hardrush.core.lobby.plan.PackManifest;
import java.util.*;

/**
 * Who a draft credits when it is published. Until someone edits the credits page, {@code lines} is null and the
 * credits follow the participants; once edited, they are the edited lines, and of the participants only those who
 * first joined the draft after that edit ({@code known} holds who was there) are added. A participant the editor
 * removed therefore stays removed.
 */
public record DraftCredits(List<String> lines, Set<UUID> known) {
    /** Never edited: everyone who took part. */
    public static final DraftCredits FOLLOW = new DraftCredits(null, Set.of());

    public DraftCredits {
        lines = lines == null ? null : List.copyOf(lines);
        known = known == null ? Set.of() : Set.copyOf(known);
    }

    /** Credits starting from {@code authors}, as when a draft revises someone else's pack; every participant is added. */
    public static DraftCredits seeded(List<String> authors) { return new DraftCredits(authors, Set.of()); }

    /** The credits page as just edited, with everyone who took part so far counted as seen by the editor. */
    public static DraftCredits edited(List<String> parsedLines, Collection<UUID> participantIds) {
        return new DraftCredits(parsedLines, new HashSet<>(participantIds));
    }

    /** A participant as the credits see them. */
    public record Contributor(UUID id, String name) {
        public Contributor { Objects.requireNonNull(id); Objects.requireNonNull(name); }
    }

    /** The authors to publish: the lines, then each participant not yet seen by an edit, without repeats, at most {@link PackManifest#MAX_AUTHORS}. */
    public List<String> authors(List<Contributor> participants) {
        var authors = new LinkedHashSet<String>();
        if (lines != null) authors.addAll(lines);
        for (var participant : participants)
            if (!known.contains(participant.id())) authors.add(participant.name());
        return authors.stream().limit(PackManifest.MAX_AUTHORS).toList();
    }
}
