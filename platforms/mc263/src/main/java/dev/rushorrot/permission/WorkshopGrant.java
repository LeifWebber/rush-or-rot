package dev.rushorrot.permission;

import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyDimension;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.PermissionSetUnion;

/**
 * The 2 levels a builder holds while standing in their own draft (issue 145), wrapped around the real permissions so
 * {@link RushOrRotPermissions#hasReal} can see through it: vanilla commands and packets see a game master, the mod's own
 * checks never do. What those 2 levels may reach is {@link DraftCommandScope}'s job.
 */
public record WorkshopGrant(LevelBasedPermissionSet real) implements LevelBasedPermissionSet {
    @Override public PermissionLevel level() {
        return real.level().isEqualOrHigherThan(PermissionLevel.GAMEMASTERS) ? real.level() : PermissionLevel.GAMEMASTERS;
    }

    /**
     * What {@code player} holds right now: {@code real} plus the draft's 2 levels while building, or {@code real} as is.
     * A real operator of level 2 or more is never wrapped, so nothing about them changes. Off the server thread (where
     * the building state is not safe to read) only the real permissions count.
     */
    public static LevelBasedPermissionSet effective(ServerPlayer player, LevelBasedPermissionSet real) {
        if (real.level().isEqualOrHigherThan(PermissionLevel.GAMEMASTERS) || !(player.level() instanceof ServerLevel level)
                || !LobbyDimension.isWorkshop(level) || !level.getServer().isSameThread()) return real;
        return PlayerProfiles.building(player) ? new WorkshopGrant(real) : real;
    }

    /** {@link #effective} for a set vanilla hands out as a plain {@link PermissionSet}. */
    public static PermissionSet effective(ServerPlayer player, PermissionSet real) {
        return real instanceof LevelBasedPermissionSet levels ? effective(player, levels) : real;
    }

    /** Whether {@code player} holds the draft's 2 levels right now. */
    public static boolean active(ServerPlayer player) { return player.permissions() instanceof WorkshopGrant; }

    /** {@code permissions} without any workshop grant in it. */
    public static PermissionSet real(PermissionSet permissions) {
        if (permissions instanceof WorkshopGrant grant) return grant.real();
        // CommandSourceStack.withMaximumPermission unions sets; a grant inside one must not count either.
        if (permissions instanceof PermissionSetUnion union && union.getPermissions().stream().anyMatch(WorkshopGrant.class::isInstance))
            return permission -> union.getPermissions().stream().anyMatch(set -> real(set).hasPermission(permission));
        return permissions;
    }
}
