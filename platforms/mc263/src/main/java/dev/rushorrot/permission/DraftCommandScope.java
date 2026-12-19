package dev.rushorrot.permission;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.rushorrot.core.lobby.workshop.DraftCommandRules;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.permission.mixin.CommandSourceStackAccessor;
import dev.rushorrot.world.LobbyDimension;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import org.jspecify.annotations.Nullable;

/**
 * What a builder's 2 draft levels ({@link WorkshopGrant}) may reach (issue 145): the draft and nothing else. A command
 * source is <em>restricted</em> when it runs in a workshop draft and is neither the console (or RCON) nor sent by a
 * player who really is a 2-level operator. That covers the builder, the command blocks and minecarts they place (vanilla
 * gives those 2 levels of their own) and whatever {@code execute as} turns them into, because the scope follows where a
 * command runs rather than who runs it. A restricted source
 * <ul>
 * <li>runs only the commands {@link DraftCommandRules} allows, and its player sees only those in the command tree;</li>
 * <li>resolves selectors, names and UUIDs to entities of its own draft only;</li>
 * <li>names no other dimension and cannot be moved into one by an {@code execute} modifier.</li>
 * </ul>
 * Besides commands: no entity but a player crosses a draft's edge (players are {@code ProtectionRuntime.rejectMove}'s),
 * nothing in a draft uses a portal, and entities loaded in a draft join no scoreboard team. Structure templates saved in
 * a draft stay the draft's own ({@code world/DraftTemplates}). What the draft's command blocks report stays in the draft
 * too ({@link #unattended}). The mixins in this package only ask here.
 */
public final class DraftCommandScope {
    /** What a refused command says, in the command's own failure colour. */
    public static final String REFUSAL = "工坊里不能使用这个命令";
    private static final SimpleCommandExceptionType OTHER_DIMENSION =
            new SimpleCommandExceptionType(Component.literal("工坊里的命令只能作用于本草稿"));

    private DraftCommandScope() {}

    public static void initialize() {
        // Vanilla resends the level and the command tree while teleporting, but before the player stands in the new
        // level: at that moment the grant still follows the old one. Send them again once the move is done.
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> {
            if (LobbyDimension.isWorkshop(origin) || LobbyDimension.isWorkshop(destination)) resync(player);
        });
    }

    /** Tells the client its operator level and command tree again, after the grant may have changed. */
    public static void resync(ServerPlayer player) {
        if (player.connection != null) player.level().getServer().getPlayerList().sendPlayerPermissionLevel(player);
    }

    // ---- Who is restricted --------------------------------------------------------------------------------------

    public static boolean restricted(CommandSourceStack source) {
        // A console line typed while the server is still starting carries a source built before any level existed
        // (26.3 builds it as the line is read); vanilla runs it with a null level, so it is in no draft.
        var level = source.getLevel();
        if (level == null || !LobbyDimension.isWorkshop(level)) return false;
        var origin = ((CommandSourceStackAccessor) source).ror$source();
        if (origin == source.getServer() || origin instanceof RconConsoleSource) return false;
        return originPlayer(source).filter(player -> RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_GAMEMASTER)).isEmpty();
    }

    /**
     * The player who sent the command, whatever entity {@code execute as} has made it run as since; empty for command
     * blocks, minecarts, signs and the like.
     */
    private static Optional<ServerPlayer> originPlayer(CommandSourceStack source) {
        var origin = ((CommandSourceStackAccessor) source).ror$source();
        if (source.getEntity() instanceof ServerPlayer player && player.commandSource() == origin) return Optional.of(player);
        for (var player : source.getServer().getPlayerList().getPlayers())
            if (player.commandSource() == origin) return Optional.of(player);
        return Optional.empty();
    }

    // ---- Commands -----------------------------------------------------------------------------------------------

    /**
     * Whether a restricted {@code sender} may run the parsed command starting at {@code top}: each root command in it,
     * the first one and every one after an {@code execute … run}, must pass {@link DraftCommandRules}.
     */
    public static <S> boolean admits(CommandSourceStack sender, CommandContext<S> top, CommandNode<S> root) {
        boolean byPlayer = originPlayer(sender).isPresent();
        var invocation = new ArrayList<String>();
        for (var context = top; context != null; context = context.getChild()) {
            var nodes = context.getNodes();
            if (nodes.isEmpty()) continue;
            var first = nodes.getFirst().getNode();
            // run redirects to the root: what follows is a new root command. Any other redirect continues execute.
            if (root.getChild(first.getName()) == first) {
                if (!DraftCommandRules.allows(invocation, byPlayer)) return false;
                invocation.clear();
            }
            for (var parsed : nodes) invocation.add(token(parsed.getNode()));
        }
        return DraftCommandRules.allows(invocation, byPlayer);
    }

    /**
     * Vanilla's {@code Commands.fillUsableCommands} for a restricted player: the same copy of every node the player can
     * use, minus the paths {@link DraftCommandRules} refuses, so completion offers only what works in the draft.
     */
    public static <S> void fillUsable(CommandNode<S> source, CommandNode<S> target, S filter, Map<CommandNode<S>, CommandNode<S>> converted,
            List<String> path) {
        for (var child : source.getChildren()) {
            if (!child.canUse(filter)) continue;
            path.add(token(child));
            if (DraftCommandRules.allows(path, true)) {
                var builder = child.createBuilder();
                if (builder.getRedirect() != null) builder.redirect(converted.get(builder.getRedirect()));
                var node = builder.build();
                converted.put(child, node);
                target.addChild(node);
                if (!child.getChildren().isEmpty()) fillUsable(child, node, filter, converted, path);
            }
            path.removeLast();
        }
    }

    private static String token(CommandNode<?> node) {
        return node instanceof LiteralCommandNode<?> ? node.getName() : DraftCommandRules.argument(node.getName());
    }

    // ---- Command blocks ------------------------------------------------------------------------------------------

    /** Told to whoever places a command block in a draft: installing a pack removes it ({@code TileSanitizer}). */
    public static final String COMMAND_BLOCK_STAYS = "**命令方块**只在草稿里生效 · 发布后不会随大厅保留";

    /** A command block was put down in {@code level} by {@code by}, real operators included: no pack keeps it. */
    public static void placedCommandBlock(Level level, @Nullable LivingEntity by) {
        if (by instanceof ServerPlayer player && level instanceof ServerLevel server && LobbyDimension.isWorkshop(server))
            Notices.hint(player, COMMAND_BLOCK_STAYS);
    }

    /**
     * Whether what {@code source} reports to operators ({@code CommandSourceStack.broadcastToAdmins}) stays in its
     * draft: it runs in one and no person sent it, so a command block, a command block minecart, or whatever they run
     * {@code execute as}. A repeating command block reports twenty times a second; vanilla would put each line in the
     * chat of every operator on the server, those in a round included, and in the server log. Operators in the same
     * draft still see it and the block keeps its last output. Commands people send keep vanilla's audit trail.
     */
    public static boolean unattended(CommandSourceStack source) {
        var level = source.getLevel();
        if (level == null || !LobbyDimension.isWorkshop(level)) return false;
        var origin = ((CommandSourceStackAccessor) source).ror$source();
        return origin != source.getServer() && !(origin instanceof RconConsoleSource) && originPlayer(source).isEmpty();
    }

    /** The {@code players} in the level {@code source} runs in. */
    public static List<ServerPlayer> inSameLevel(CommandSourceStack source, List<ServerPlayer> players) {
        var level = source.getLevel();
        return players.stream().filter(player -> player.level() == level).toList();
    }

    // ---- Entities and dimensions --------------------------------------------------------------------------------

    /** What a selector found, cut down to the draft a restricted source runs in. */
    public static <E extends Entity> List<E> sameDraft(CommandSourceStack source, List<E> found) {
        if (found.isEmpty() || !restricted(source)) return found;
        var level = source.getLevel();
        if (found.stream().allMatch(entity -> entity.level() == level)) return found;
        return found.stream().filter(entity -> entity.level() == level).toList();
    }

    /**
     * The sources an {@code execute} modifier made of a restricted {@code input}, without any that moved to another
     * level or run as an entity outside it ({@code execute on owner}, {@code origin} and the like skip selectors).
     */
    public static <T> Collection<T> stayInDraft(T input, Collection<T> produced) {
        if (!(input instanceof CommandSourceStack source) || produced.isEmpty() || !restricted(source)) return produced;
        var level = source.getLevel();
        var kept = new ArrayList<T>(produced.size());
        for (var next : produced)
            if (next instanceof CommandSourceStack stack && stack.getLevel() == level
                    && (stack.getEntity() == null || stack.getEntity().level() == level)) kept.add(next);
        return kept;
    }

    /** A dimension argument of a restricted source must name its own draft ({@code execute in}, {@code clone from}). */
    public static void requireOwnDimension(CommandSourceStack source, ServerLevel named) throws CommandSyntaxException {
        if (named != source.getLevel() && restricted(source)) throw OTHER_DIMENSION.create();
    }

    // ---- Crossing a draft's edge ---------------------------------------------------------------------------------

    /**
     * Whether a non-player {@code entity} is kept from moving between a draft and any other level, either way, through
     * a portal or otherwise. A command block minecart that left would run its commands unrestricted elsewhere; an ender
     * pearl summoned in a draft with a round mob as its owner would pull that mob out of its world. Players are
     * {@code ProtectionRuntime.rejectMove}'s.
     */
    public static boolean keepsInDraft(Entity entity, TeleportTransition transition) {
        return !(entity instanceof ServerPlayer) && entity.level() instanceof ServerLevel from && transition.newLevel() != from
                && (LobbyDimension.isWorkshop(from) || LobbyDimension.isWorkshop(transition.newLevel()));
    }

    /**
     * Whether {@code entity} may not start a portal's teleport at all: nothing in a draft may. Working out where a
     * portal leads already changes the destination (an end portal builds the obsidian platform in the real End).
     */
    public static boolean refusesPortal(Entity entity) {
        return entity.level() instanceof ServerLevel level && LobbyDimension.isWorkshop(level);
    }

    /** Whether {@code entity}, loaded in a draft, is kept out of the server's scoreboard teams. */
    public static boolean refusesTeams(Entity entity) {
        return entity.level() instanceof ServerLevel level && LobbyDimension.isWorkshop(level);
    }
}
