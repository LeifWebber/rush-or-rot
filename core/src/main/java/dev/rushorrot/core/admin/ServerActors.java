package dev.rushorrot.core.admin;

import java.util.Optional;

/**
 * Audit actors that are the server itself rather than a person: {@code server:} followed by what made it act. Player
 * actors are {@code entity:<uuid>} and the console {@code console:<name>}.
 */
public final class ServerActors {
    public static final String PREFIX = "server:";
    /** The server opened a season because the build carries new rules (docs/plan/赛季与版本升级.md, section 3). */
    public static final String RULES_UPGRADE = PREFIX + "rules-upgrade";
    /** The server gave up a round whose recovery failed, as {@code ror.recovery.autoVoid} allows. */
    public static final String AUTO_RECOVERY = PREFIX + "auto-recovery";

    private ServerActors() {}

    /** How an operator reads {@code actor} when the server itself acted; empty for any other actor. */
    public static Optional<String> name(String actor) {
        if (actor == null || !actor.startsWith(PREFIX)) return Optional.empty();
        return Optional.of(switch (actor) {
            case RULES_UPGRADE -> "服务器（规则升级）";
            case AUTO_RECOVERY -> "服务器（故障自动处理）";
            default -> "服务器";
        });
    }
}
