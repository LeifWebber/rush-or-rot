package dev.rushorrot.permission;

import dev.rushorrot.core.lobby.workshop.WorkshopAccess;
import dev.rushorrot.core.lobby.workshop.WorkshopAccess.Grant;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster.Role;
import dev.rushorrot.permission.mixin.CommandSourceStackAccessor;
import java.util.Optional;
import java.util.function.Predicate;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.players.NameAndId;

/**
 * The one place the mod asks who may do what (issue 145). Every check of the mod's own features goes through here and
 * looks only at <em>real</em> permissions: the operator list, the workshop roster ({@link WorkshopRosters}) and a
 * permission plugin's nodes through fabric-permissions-api. Whatever vanilla sees through {@code permissions()} may
 * carry a temporary grant (a builder's 2 levels inside their draft, {@link WorkshopGrant}); that grant is for vanilla
 * commands only and must never open a Rush or Rot feature.
 * <p>
 * Workshop roles are a union: a workshop administrator is a real 4-level operator, a roster administrator or a holder of
 * {@link #WORKSHOP_ADMIN_NODE}; a builder is an administrator, a roster builder or a holder of
 * {@link #WORKSHOP_BUILD_NODE}. A 2-level operator gets no workshop role from that alone.
 */
public final class RushOrRotPermissions {
    /** Permission-plugin node granting the builder role. */
    public static final String WORKSHOP_BUILD_NODE = "rush_or_rot.workshop.build";
    /** Permission-plugin node granting the workshop administrator role. */
    public static final String WORKSHOP_ADMIN_NODE = "rush_or_rot.workshop.admin";

    /** Operator level 2: match diagnostics, administrative spectating, {@code /ror admin} itself. */
    public static final PermissionCheck OP_GAMEMASTER = Commands.LEVEL_GAMEMASTERS;
    /** Operator level 3: running the match. */
    public static final PermissionCheck OP_ADMIN = Commands.LEVEL_ADMINS;
    /** Operator level 4: records, recovery, developer tools; also makes a workshop administrator. */
    public static final PermissionCheck OP_OWNER = Commands.LEVEL_OWNERS;

    private RushOrRotPermissions() {}

    // ---- Real operator levels -----------------------------------------------------------------------------------

    /**
     * The player's operator permissions as the server's operator list grants them, never a temporary grant: vanilla's
     * {@code getProfilePermissions} is left alone, {@code ServerPlayer.permissions()} is what carries the grant.
     */
    public static PermissionSet realPermissions(ServerPlayer player) {
        return player.level().getServer().getProfilePermissions(player.nameAndId());
    }

    public static boolean isRealOp(ServerPlayer player, PermissionCheck level) { return level.check(realPermissions(player)); }

    /**
     * Whether a command source really holds {@code level}. Consoles, RCON, command blocks and functions carry their own
     * fixed levels; a player's source carries the player's, without the 2 levels a builder holds in their draft
     * ({@link WorkshopGrant}), so no command of the mod ever counts those.
     */
    public static boolean hasReal(CommandSourceStack source, PermissionCheck level) {
        return level.check(WorkshopGrant.real(source.permissions()));
    }

    /** {@link #hasReal} as a brigadier requirement. */
    public static Predicate<CommandSourceStack> require(PermissionCheck level) { return source -> hasReal(source, level); }

    /**
     * The player who sent the command themselves, if one did. {@code execute as} swaps the entity of a source but not
     * its sender, so a command block or a console cannot borrow a player's workshop role this way.
     */
    public static Optional<ServerPlayer> sender(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer player && ((CommandSourceStackAccessor) source).ror$source() == player.commandSource()
                ? Optional.of(player) : Optional.empty();
    }

    // ---- Workshop roles -----------------------------------------------------------------------------------------

    public static boolean isWorkshopBuilder(ServerPlayer player) { return workshopGrant(player, Role.BUILDER).granted(); }
    public static boolean isWorkshopAdmin(ServerPlayer player) { return workshopGrant(player, Role.ADMIN).granted(); }

    /** A source a player sent uses that player's role; any other source needs the real 4 levels of a console. */
    public static boolean isWorkshopBuilder(CommandSourceStack source) {
        return hasReal(source, OP_OWNER) || sender(source).filter(RushOrRotPermissions::isWorkshopBuilder).isPresent();
    }
    public static boolean isWorkshopAdmin(CommandSourceStack source) {
        return hasReal(source, OP_OWNER) || sender(source).filter(RushOrRotPermissions::isWorkshopAdmin).isPresent();
    }

    public static Predicate<CommandSourceStack> requireWorkshopBuilder() { return RushOrRotPermissions::isWorkshopBuilder; }
    public static Predicate<CommandSourceStack> requireWorkshopAdmin() { return RushOrRotPermissions::isWorkshopAdmin; }

    /** Where an online player's {@code role} comes from; the roster pages grey out what they cannot take back. */
    public static Grant workshopGrant(ServerPlayer player, Role role) {
        var roster = WorkshopRosters.roster(player.level().getServer());
        var id = player.getUUID();
        return WorkshopAccess.of(role, new WorkshopAccess.Facts(isRealOp(player, OP_OWNER),
                node(player, WORKSHOP_ADMIN_NODE), node(player, WORKSHOP_BUILD_NODE),
                roster.has(Role.ADMIN, id), roster.has(Role.BUILDER, id)));
    }

    /**
     * The same for a player who is not online. Permission plugins answer offline queries only asynchronously, so their
     * nodes are not seen here; the roster pages only show offline players and never decide access with this.
     */
    public static Grant workshopGrant(MinecraftServer server, NameAndId player, Role role) {
        var online = server.getPlayerList().getPlayer(player.id());
        if (online != null) return workshopGrant(online, role);
        var roster = WorkshopRosters.roster(server);
        return WorkshopAccess.of(role, new WorkshopAccess.Facts(OP_OWNER.check(server.getProfilePermissions(player)), false, false,
                roster.has(Role.ADMIN, player.id()), roster.has(Role.BUILDER, player.id())));
    }

    private static boolean node(ServerPlayer player, String node) {
        return Permissions.getPermissionValue(player, node) == TriState.TRUE;
    }
}
