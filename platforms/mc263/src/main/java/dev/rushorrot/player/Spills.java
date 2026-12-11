package dev.rushorrot.player;

import dev.rushorrot.notice.Notices;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * The one way to hand a player items that may not fit (docs/plan/要塞指针.md 3): what finds no room in the backpack
 * drops at the player's feet, and the player is warned once on the action bar how many stacks lie there, since a dropped
 * item vanishes after five minutes. Drops of one moment add up into a single warning, given once the player is out in
 * the world and can see it. The count lives in memory only: a restart forgets an unannounced spill.
 */
public final class Spills {
    /** Stacks lying in {@code level}, not yet announced. */
    private record Owed(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> level, int stacks) {}
    /** Server → player → what was dropped at that player's feet and not yet announced. */
    private static final Map<MinecraftServer, Map<UUID, Owed>> PENDING = new WeakHashMap<>();

    private Spills() {}

    /** Into the backpack; what does not fit drops at the player's feet and is announced. */
    public static void give(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty()) return;
        // A partial fit still answers true and leaves the rest in the stack.
        player.getInventory().add(stack);
        if (!stack.isEmpty()) drop(player, java.util.List.of(stack));
    }

    /** Straight to the player's feet, announced: what an earlier hand-out already found no room for. */
    public static void drop(ServerPlayer player, Iterable<ItemStack> stacks) {
        int dropped = 0;
        for (var stack : stacks) {
            if (stack.isEmpty()) continue;
            player.spawnAtLocation(player.level(), stack);
            dropped++;
        }
        if (dropped == 0) return;
        var level = player.level().dimension();
        // Stacks left in another level are no longer at these feet: only this level's count.
        PENDING.computeIfAbsent(player.level().getServer(), s -> new HashMap<>()).merge(player.getUUID(), new Owed(level, dropped),
                (before, now) -> new Owed(level, (before.level.equals(level) ? before.stacks : 0) + now.stacks));
    }

    /** Stacks dropped at {@code player}'s feet and not yet announced. */
    public static int pending(ServerPlayer player) {
        var pending = PENDING.get(player.level().getServer());
        var owed = pending == null ? null : pending.get(player.getUUID());
        return owed == null ? 0 : owed.stacks;
    }

    /**
     * Server thread, every tick: warns each player owed a warning once it can see the action bar, unlocked and past the
     * loading screen, then forgets the count. A player who has left the level the stacks lie in (died, pulled back to
     * camp, a new round) is no longer at them: that count is forgotten unsaid.
     */
    public static void tick(MinecraftServer server) {
        var pending = PENDING.get(server);
        if (pending == null || pending.isEmpty()) return;
        for (var player : server.getPlayerList().getPlayers()) {
            var owed = pending.get(player.getUUID());
            if (owed == null) continue;
            if (!owed.level.equals(player.level().dimension()) || !player.isAlive()) { pending.remove(player.getUUID()); continue; }
            if (PlayerProfiles.isLocked(player) || !ClientLevelLoad.loaded(player)) continue;
            pending.remove(player.getUUID());
            Notices.warn(player, "背包满了 · " + Notices.key(owed.stacks) + " 件物品掉在你脚下");
        }
    }
}
