package dev.rushorrot.core.record;

import java.util.Objects;

/**
 * The build a season started under (docs/plan/赛季与版本升级.md, section 3): the mod version and the rules version, the
 * newest section of the public rules sheet. A start whose build carries another rules version opens a new season.
 *
 * @param season       the season's number
 * @param modVersion   the whole mod version, build metadata included ({@code 0.1.0-alpha+mc26.3})
 * @param rulesVersion the rules version ({@code 0.1.0-alpha})
 * @param automatic    whether the server opened the season itself because the rules changed
 */
public record SeasonEdition(int season, String modVersion, String rulesVersion, boolean automatic) {
    public SeasonEdition {
        if (season < 1) throw new IllegalArgumentException("Invalid season");
        modVersion = text(modVersion, "modVersion");
        rulesVersion = text(rulesVersion, "rulesVersion");
    }

    private static String text(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank() || value.length() > 64) throw new IllegalArgumentException("Invalid " + name);
        return value;
    }
}
