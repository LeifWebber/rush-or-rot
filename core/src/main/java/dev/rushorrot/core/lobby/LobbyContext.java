package dev.rushorrot.core.lobby;

/** Service-specific availability: recovery can allow RULES without enabling history or displays. */
public enum LobbyContext {
    RULES, HISTORY, DISPLAY;
    public boolean readOnly() { return this == RULES || this == HISTORY; }
}
