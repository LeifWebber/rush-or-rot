package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackLook;
import dev.rushorrot.core.lobby.plan.PackManifest;
import java.util.Objects;

/**
 * What {@code rush_or_rot/lobby/current.json} records about the installed lobby (design 10.1): the install sequence, its
 * dimension, the pack it came from and the effective plan. The plan is taken from here on restart; the pack is not
 * read again.
 */
public record LobbyInstallation(int seq, String dimension, Pack pack, LobbyPlan plan, State state) {
    /** Only complete installs are ever written; an unknown state is a broken file. */
    public enum State { COMPLETE }

    /** {@code look} null reads as {@link PackLook#NONE}: installations recorded before packs had one. */
    public record Pack(String id, String name, int version, PackCredits credits, String sha256, PackLook look) {
        public Pack {
            if (credits == null) credits = PackCredits.EMPTY;
            if (look == null) look = PackLook.NONE;
        }
        public static Pack of(PackManifest manifest, String sha256) {
            return new Pack(manifest.id(), manifest.name(), manifest.version(), manifest.credits(), sha256, manifest.look());
        }
        public Pack withSha256(String sha256) { return new Pack(id, name, version, credits, sha256, look); }
    }

    public LobbyInstallation {
        Objects.requireNonNull(dimension); Objects.requireNonNull(pack); Objects.requireNonNull(plan); Objects.requireNonNull(state);
    }
}
