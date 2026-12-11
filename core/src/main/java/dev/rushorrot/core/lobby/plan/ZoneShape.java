package dev.rushorrot.core.lobby.plan;

import java.util.Locale;

/** A zone marker's shape; tagged as {@code ror.shape.<lowercase name>}. */
public enum ZoneShape {
    /** Contiguous floor of the start block's material (plus extra materials) on the marker's layer. */
    FLOOD,
    /** A box whose bottom face is centred on the marker's cell; with materials, only their blocks in it ({@link BoxFloor}). */
    BOX;

    public String tagName() { return name().toLowerCase(Locale.ROOT); }
}
