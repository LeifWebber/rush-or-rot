package dev.rushorrot.core.record;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Whether players are told that a season opened (docs/plan/赛季与版本升级.md, section 4): only a season the server
 * opened itself because the rules changed, and only while it is the latest. Each player is told once, the first time
 * they join during it; the records keep who has been told.
 */
public final class SeasonNotice {
    private SeasonNotice() {}

    /**
     * The edition to tell of, given the latest season and every recorded edition: the latest season's, when the server
     * opened it automatically; empty for a season an administrator started, or one without an edition.
     */
    public static Optional<SeasonEdition> due(Season latest, List<SeasonEdition> editions) {
        Objects.requireNonNull(latest); Objects.requireNonNull(editions);
        return editions.stream().filter(edition -> edition.season() == latest.number() && edition.automatic()).findFirst();
    }
}
