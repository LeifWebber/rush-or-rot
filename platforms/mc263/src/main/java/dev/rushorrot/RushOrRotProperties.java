package dev.rushorrot;

/** Production system properties, read at the point of use. */
public final class RushOrRotProperties {
    private RushOrRotProperties() {}

    public static final String COMPETITION_ENABLED = "ror.competition.enabled";
    public static final String STORAGE_FULL_CHECKPOINT_INTERVAL_SECONDS = "ror.storage.fullCheckpointIntervalSeconds";
    public static final String STORAGE_MINIMUM_FREE_BYTES = "ror.storage.minimumFreeBytes";
    /** showDistance, hideDistance, darken and darkenDistance; read once per server start. */
    public static final String HUNT_BOSS_BAR_PREFIX = "ror.hunt.bossBar.";

    /** The competition runtime (lobby, rounds, profiles); on unless started with {@code -Dror.competition.enabled=false}. */
    public static boolean competitionEnabled() { return unlessFalse(COMPETITION_ENABLED); }

    /**
     * A switch that is on by default: only the value {@code false} turns it off. A bare {@code -Dname} or a misspelt
     * value leaves it on, where {@link Boolean#parseBoolean} would quietly read both as off.
     */
    private static boolean unlessFalse(String name) { return !"false".equalsIgnoreCase(System.getProperty(name)); }
    /** Vanilla's own autosave period; each point still costs one native save on the server thread. */
    public static final long DEFAULT_FULL_CHECKPOINT_INTERVAL_SECONDS = 300L;
    public static long fullCheckpointIntervalSeconds() { return Long.getLong(STORAGE_FULL_CHECKPOINT_INTERVAL_SECONDS, DEFAULT_FULL_CHECKPOINT_INTERVAL_SECONDS); }
    public static String minimumFreeBytes() { return System.getProperty(STORAGE_MINIMUM_FREE_BYTES); }

    /**
     * Whether a round that cannot be resumed after a fault is voided by the server at once, so play goes on with the
     * next round; on unless set to false, which keeps it quarantined for an owner's {@code /ror admin recovery}
     * or {@code close-recovery}, as the crash regressions need to inspect it.
     */
    public static final String RECOVERY_AUTO_VOID = "ror.recovery.autoVoid";
    public static boolean recoveryAutoVoid() { return unlessFalse(RECOVERY_AUTO_VOID); }

    /**
     * Whether ServerReplay footage shows each player disguised as a monster with their name above its head; on unless
     * set to false. Never affects what a client is shown in the game itself.
     */
    public static final String REPLAY_NAME_TAGS = "ror.replay.nameTags";
    public static boolean replayNameTags() { return unlessFalse(REPLAY_NAME_TAGS); }

    /** Horizontal size limit of a lobby pack, in blocks per axis. */
    public static final String LOBBY_MAX_SIZE = "ror.lobby.maxSize";
    public static final int DEFAULT_LOBBY_MAX_SIZE = 256, MIN_LOBBY_MAX_SIZE = 64, MAX_LOBBY_MAX_SIZE = 512;
    /** Clamped to 64–512, so a typo cannot lift the limit that keeps hostile packs small. */
    public static int lobbyMaxSize() {
        return Math.clamp(Integer.getInteger(LOBBY_MAX_SIZE, DEFAULT_LOBBY_MAX_SIZE), MIN_LOBBY_MAX_SIZE, MAX_LOBBY_MAX_SIZE);
    }
}
