package dev.rushorrot.core.round;

/**
 * Why a rule rejected a player's own request, for the few cases where the player must be told apart.
 * Every other rejection stays a plain {@link IllegalStateException}: its message is diagnostic text for logs and
 * administrators, never player copy. Player wording lives in the platform layer.
 */
public enum Refusal {
    /**
     * Transient and rare: a full checkpoint is being saved, or too many player requests are already queued. (A write in
     * flight is not a reason: player requests wait for it.) Retrying shortly will work; an administrator's request still
     * gets it while an earlier change is committing.
     */
    BUSY,
    /** World or profile adapters are not attached yet. */
    NOT_READY,
    /** After a restart, the countdown waits for players who were ready before it. */
    RESTART_WAIT,
    /** The round is settling or shutting down; no new competitive action is accepted. */
    FROZEN,
    /** Storage or adapter failure isolated the round until an administrator acts. */
    SUSPENDED,
    /** The player left the assembly circle while the request was being recorded. */
    LEFT_ASSEMBLY,
    /** A camp monster holding a revival totem must revive before hunting, choosing or trading. */
    REVIVAL_FIRST,
    NOT_ENOUGH_COINS,
    /** Fewer camp emeralds than a revival supply at the wandering trader costs. */
    NOT_ENOUGH_EMERALDS,
    /** A creeper tried to deploy without a sortie ticket. */
    CREEPER_LOCKED,
    /** No online human has enough bounty stars to unlock the creeper. */
    CREEPER_NO_QUARRY,
    /** The creeper's chosen human has fewer than three bounty stars. */
    CREEPER_LOW_STARS,
    /** A skeleton's reserve arrows (备箭) ran out; the next one is still coming. */
    NO_ARROWS,
    /** The chosen human defeated this monster a moment ago; others may be hunted at once. */
    HUNT_LOCKED,
    /** As many monsters as the human's stars allow are already out on it; a slot frees when one of them ends. */
    HUNT_FULL,
    /** An administrator paused the race; monsters wait in the camp until it resumes. */
    PAUSED,
    /** Every vault key of the kind waits in the camp locker: only one taken out of it opens a vault. */
    KEYS_STORED,
    /** The witch's totem trade needs the coins spent at her to reach {@link TotemTrade#spendThreshold} first. */
    TOTEM_SPEND_SHORT,
    /** The witch has no revival totem in stock to trade. */
    TOTEM_OUT_OF_STOCK,
    /** A merchant owes nothing of what was claimed ({@link Claim}); a dialog opened before it was claimed elsewhere. */
    NOTHING_TO_CLAIM,
    /** Any other rule rejection; the caller supplies the wording for its own context. */
    REJECTED;

    /** A rule rejection that carries its {@link Refusal}; the message remains diagnostic only. */
    public static final class Exception extends IllegalStateException {
        private final Refusal refusal;
        public Exception(Refusal refusal, String diagnostic) {
            super(diagnostic);
            this.refusal = java.util.Objects.requireNonNull(refusal);
        }
        public Refusal refusal() { return refusal; }
    }
}
