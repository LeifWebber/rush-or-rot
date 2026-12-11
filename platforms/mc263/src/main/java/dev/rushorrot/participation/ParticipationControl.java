package dev.rushorrot.participation;

import dev.rushorrot.permission.RushOrRotPermissions;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.player.PlayerProfiles;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Administrator exits (withdraw / disqualify) and the input seal while one commits. Players have no self-service exit:
 * a human who gives up dies the vanilla way and joins the monsters; one who must leave just disconnects.
 */
public final class ParticipationControl {
    private record Binding(RoundSession session, PlayerProfiles profiles) {}
    private static final Map<MinecraftServer, Binding> BINDINGS = new IdentityHashMap<>();
    private ParticipationControl() {}

    public static void configure(MinecraftServer server, RoundSession session, PlayerProfiles profiles) {
        BINDINGS.put(server, new Binding(session, profiles));
    }
    public static void close(MinecraftServer server) { BINDINGS.remove(server); }

    public static void registerCommands() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            var admin = Commands.literal("admin").requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_GAMEMASTER));
            for (var action : List.of("disqualify", "withdraw")) {
                admin.then(Commands.literal(action).requires(RushOrRotPermissions.require(RushOrRotPermissions.OP_ADMIN))
                        .then(Commands.argument("player", StringArgumentType.word())
                                .suggests((c, builder) -> {
                                    var b = BINDINGS.get(c.getSource().getServer());
                                    if (b != null) b.session.snapshot().ifPresent(r -> r.participants().values().stream()
                                            .filter(p -> p.role() != ParticipantRole.DISQUALIFIED)
                                            .map(Participant::name).filter(n -> n.toLowerCase(java.util.Locale.ROOT)
                                                    .startsWith(builder.getRemainingLowerCase())).forEach(builder::suggest));
                                    return builder.buildFuture();
                                })
                                .executes(c -> administrativeExit(c.getSource(), StringArgumentType.getString(c, "player"),
                                        dev.rushorrot.admin.AdminCommands.DEFAULT_REASON, destination(action), null))
                                .then(Commands.argument("reason", StringArgumentType.greedyString())
                                        .executes(c -> administrativeExit(c.getSource(), StringArgumentType.getString(c, "player"),
                                                StringArgumentType.getString(c, "reason"), destination(action), null)))));
            }
            dispatcher.register(Commands.literal("ror").then(admin));
        });
    }

    private static ParticipantRole destination(String action) {
        return action.equals("disqualify") ? ParticipantRole.DISQUALIFIED : ParticipantRole.WITHDRAWN;
    }

    /** Shared by the commands and the operator panel; {@code after} runs once the outcome was told, may be null. */
    public static int administrativeExit(CommandSourceStack source, String input, String reason, ParticipantRole destination,
            Runnable after) {
        if (!RushOrRotPermissions.hasReal(source, RushOrRotPermissions.OP_ADMIN)) return done(after, 0);
        var b = BINDINGS.get(source.getServer());
        var round = b == null ? null : b.session.snapshot().orElse(null);
        if (round == null) { source.sendFailure(Component.literal("正式轮次尚未就绪。")); return done(after, 0); }
        var matches = round.participants().values().stream()
                .filter(p -> p.id().toString().equalsIgnoreCase(input) || p.name().equalsIgnoreCase(input)).toList();
        if (matches.size() != 1) {
            source.sendFailure(Component.literal("玩家不存在或名称不唯一；可填写本轮玩家 UUID（支持离线玩家）。"));
            return done(after, 0);
        }
        var p = matches.getFirst();
        String actor = source.getEntity() == null ? "console:" + source.getTextName() : "entity:" + source.getEntity().getUUID();
        b.session.requestParticipationExit(round.roundId(), p.id(), p.role(), p.lifeSequence(), p.monsterDeploymentSequence(),
                destination, actor, reason, reply -> {
                    if (reply.success()) source.sendSuccess(() -> Component.literal(p.name() + "：" + reply.message()), true);
                    else source.sendFailure(Component.literal(reply.message()));
                    done(after, 0);
                });
        return 1;
    }

    private static int done(Runnable after, int result) { if (after != null) after.run(); return result; }

    public static boolean disabled(MinecraftServer server, UUID player) {
        var b = BINDINGS.get(server);
        return b != null && (b.session.participationExitReserved(player)
                || b.session.snapshot().map(r -> r.participants().get(player)).filter(p -> p.role().isExcluded()).isPresent());
    }

    public static boolean pending(ServerPlayer player) {
        var b = BINDINGS.get(player.level().getServer());
        return b != null && b.session.participationExitReserved(player.getUUID());
    }

    public static void reconcile(MinecraftServer server) {
        var b = BINDINGS.get(server);
        if (b == null) return;
        var round = b.session.snapshot().orElse(null);
        if (round == null) return;
        for (var p : round.participants().values()) {
            var player = server.getPlayerList().getPlayer(p.id());
            if (!p.role().isExcluded() || player == null || !b.profiles.isReady(p.id(), round)) continue;
            if (dev.rushorrot.monster.MonsterRoles.isMonster(player)) dev.rushorrot.monster.MonsterRoles.clear(player);
            b.profiles.reconcileParticipationExit(player, round);
        }
    }
}
