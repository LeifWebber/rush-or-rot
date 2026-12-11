package dev.rushorrot.core.lobby.plan;

import java.util.Set;

/**
 * A parsed marker or entity trigger. {@code shape} is set only for zones; {@code materials} (block ids such as
 * {@code minecraft:lime_wool}) only for zones: a flood zone's extra floor materials, or the only floor materials of a
 * box zone (none: the whole box); {@code boxX/Y/Z} only for box zones, otherwise zero. {@code rank} is an archive
 * stand's place, 1 to {@link ArchiveStands#MAX_RANK}, or 0: placed by position (design 4.6); every other function has 0.
 */
public record MarkerSpec(LobbyFunction function, Binding binding, ZoneShape shape, Set<String> materials,
                         int boxX, int boxY, int boxZ, int rank) {
    public MarkerSpec {
        materials = materials == null ? Set.of() : Set.copyOf(materials);
        if (!function.bindings().contains(binding))
            throw new IllegalArgumentException(function.id() + " cannot be bound as " + binding);
        if ((binding == Binding.ZONE) != (shape != null)) throw new IllegalArgumentException("shape is for zones only");
        if (shape == null && !materials.isEmpty()) throw new IllegalArgumentException("materials are for zones only");
        if (shape != ZoneShape.BOX && (boxX | boxY | boxZ) != 0) throw new IllegalArgumentException("box size is for box zones only");
        if (Math.min(boxX, Math.min(boxY, boxZ)) < 0 || Math.max(boxX, Math.max(boxY, boxZ)) > MarkerTags.MAX_BOX)
            throw new IllegalArgumentException("box size out of range");
        if (rank < 0 || rank > ArchiveStands.MAX_RANK) throw new IllegalArgumentException("rank out of range");
        if (rank != 0 && !ArchiveStands.ranked(function)) throw new IllegalArgumentException(function.id() + " takes no rank");
    }
    public MarkerSpec(LobbyFunction function, Binding binding, ZoneShape shape, Set<String> materials, int boxX, int boxY, int boxZ) {
        this(function, binding, shape, materials, boxX, boxY, boxZ, 0);
    }
    /** This marker with {@code rank} (0: placed by position). */
    public MarkerSpec withRank(int rank) {
        return new MarkerSpec(function, binding, shape, materials, boxX, boxY, boxZ, rank);
    }
    public static MarkerSpec simple(LobbyFunction function, Binding binding) {
        return new MarkerSpec(function, binding, null, Set.of(), 0, 0, 0);
    }
    public static MarkerSpec flood(LobbyFunction function, Set<String> materials) {
        return new MarkerSpec(function, Binding.ZONE, ZoneShape.FLOOD, materials, 0, 0, 0);
    }
    public static MarkerSpec box(LobbyFunction function, int x, int y, int z) {
        return box(function, x, y, z, Set.of());
    }
    /** A box that keeps only {@code materials}' blocks inside it as floor (see {@link BoxFloor}). */
    public static MarkerSpec box(LobbyFunction function, int x, int y, int z, Set<String> materials) {
        return new MarkerSpec(function, Binding.ZONE, ZoneShape.BOX, materials, x, y, z);
    }
}
