package dev.rushorrot.persistence;

import java.util.Objects;

/**
 * A start whose build carries rules other than the current season's (docs/plan/赛季与版本升级.md, section 3): what
 * {@link SqliteRoundStore#resetLive(java.nio.file.Path, java.util.Optional)} records once it has given up the round in play.
 *
 * @param modVersion            the whole version of the build starting, recorded with the season
 * @param rulesVersion          that build's rules version
 * @param occurredAtEpochMillis when the server started, as the season and its audit record it
 */
public record SeasonUpgrade(String modVersion, String rulesVersion, long occurredAtEpochMillis) {
    /** Who the records name as having opened a season the rules opened. */
    public static final String ACTOR = "server:rules-upgrade";

    public SeasonUpgrade {
        StoreValues.text(modVersion, "modVersion", 64);
        StoreValues.text(rulesVersion, "rulesVersion", 64);
        if (occurredAtEpochMillis < 0) throw new IllegalArgumentException("Invalid upgrade time");
    }

    /** {@link #modVersion} as players read it, without its build metadata ({@code 0.2.0} of {@code 0.2.0+mc26.3}). */
    public String release() {
        int build = modVersion.indexOf('+');
        return build < 0 ? modVersion : modVersion.substring(0, build);
    }

    /**
     * What a live reset made of the upgrade.
     *
     * @param season        the current season afterwards: the new one for {@link Outcome#NEW_SEASON}
     * @param previousRules the rules version the season had before, empty when it had none recorded or nothing was upgraded
     */
    public record Result(Outcome outcome, int season, java.util.Optional<String> previousRules) {
        public Result {
            Objects.requireNonNull(outcome); Objects.requireNonNull(previousRules);
            if (season < 1) throw new IllegalArgumentException("Invalid season");
        }
    }

    public enum Outcome {
        /** No upgrade asked for, or the current season already runs on its rules (a reset done again after an interruption). */
        UNCHANGED,
        /** Rounds of the current season had settled under the old rules: the next round opens a season of its own. */
        NEW_SEASON,
        /** No round of the current season had settled yet: the season simply carries the new rules from now on. */
        RELABELLED
    }
}
