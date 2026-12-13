package dev.rushorrot.admin;

import dev.rushorrot.permission.RushOrRotPermissions;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Tells operators when the competition needs them (docs/plan/管理面板二期.md 3), so nobody waits for a player to report
 * it: one chat line with a clickable way into the panel when a fault appears, and again to an operator who joins while
 * it stands. Server thread only.
 */
public final class AdminAlerts {
    private static final Map<MinecraftServer, AdminFaults.Kind> ANNOUNCED = new IdentityHashMap<>();

    private AdminAlerts() {}

    /** Called every tick with the fault of the moment; a fault that needs an operator is announced once. */
    public static void tick(MinecraftServer server, Optional<AdminFaults.Fault> fault) {
        var kind = fault.map(AdminFaults.Fault::kind).filter(AdminFaults.Kind::needsOperator).orElse(null);
        // Waiting states (checking, restoring) neither announce nor forget: the fault they came from is still the news.
        if (fault.isPresent() && kind == null) return;
        var previous = kind == null ? ANNOUNCED.remove(server) : ANNOUNCED.put(server, kind);
        if (kind == null || kind == previous) return;
        for (var player : server.getPlayerList().getPlayers()) if (admin(player)) player.sendSystemMessage(line(fault.get()));
    }

    /** An operator joining while the competition needs one hears about it. */
    public static void joined(ServerPlayer player, Optional<AdminFaults.Fault> fault) {
        fault.filter(f -> f.kind().needsOperator()).filter(f -> admin(player)).ifPresent(f -> player.sendSystemMessage(line(f)));
    }

    /** A note from this start-up an operator should know but need not act on, told to each operator who joins. */
    public static void startupNote(ServerPlayer player, String note) {
        if (admin(player)) player.sendSystemMessage(Component.literal("[怪猎速通] " + note).withStyle(ChatFormatting.YELLOW));
    }

    public static void stop(MinecraftServer server) { ANNOUNCED.remove(server); }

    static Component line(AdminFaults.Fault fault) {
        var open = Component.literal("[打开管理面板]").withStyle(style -> style.withColor(ChatFormatting.GOLD).withBold(true)
                .withClickEvent(new ClickEvent.RunCommand("/ror admin"))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("在面板里处理这个问题"))));
        return Component.literal("[怪猎速通] 比赛需要管理员处理：").withStyle(ChatFormatting.RED)
                .append(Component.literal(fault.headline() + " ").withStyle(ChatFormatting.GRAY))
                .append(open);
    }

    private static boolean admin(ServerPlayer player) {
        return RushOrRotPermissions.isRealOp(player, RushOrRotPermissions.OP_ADMIN);
    }
}
