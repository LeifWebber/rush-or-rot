package dev.rushorrot.revival;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.ItemText;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.Level;

/**
 * 遗落之地 (docs/plan/遗落之地.md): a human revived at the altar lands with a vanilla lodestone compass bound to no
 * lodestone ({@code tracked = false}), its {@link LodestoneTracker} target the previous human life's death spot. The
 * vanilla client points that needle at the target for whoever holds it, so the compass is an ordinary item: it can be
 * thrown, picked up, handed to a teammate, stolen by a monster, stored or lost with a death like anything else, and
 * never expires. Held, the action bar adds the dimension, coordinates and distance.
 *
 * <p>Only the bridge from a death to the next revival is in memory; a restart in between costs that one compass.
 */
public final class FallenCompass {
    private static final String KEY = "ror_fallen_compass";
    /** Landing within this many blocks (3D) of the spot, there is no way to find and no compass is granted. */
    static final int REACHED = 8;
    /** {@code claimed}: an altar revival has taken it into the crossing; only then is the compass granted. */
    private record Mark(UUID round, int life, GlobalPos at, boolean claimed) {}
    /** Server → player → the latest human death not yet turned into a compass. */
    private static final Map<MinecraftServer, Map<UUID, Mark>> MARKS = new WeakHashMap<>();

    private FallenCompass() {}

    /**
     * A human's captured death in a round world: the spot the next revived life is pointed back to. A fall into the
     * void leaves nothing to go back for and a spot no one can reach, so it is not remembered.
     */
    public static void died(ServerPlayer player, UUID round, int life) {
        var marks = MARKS.computeIfAbsent(player.level().getServer(), s -> new HashMap<>());
        if (player.getBlockY() < player.level().getMinY()) { marks.remove(player.getUUID()); return; }
        var at = GlobalPos.of(player.level().dimension(), player.blockPosition());
        marks.put(player.getUUID(), new Mark(round, life, at, false));
    }

    /**
     * Server thread, as an altar-revived body crosses into the round world: lets the landed life receive the compass.
     * A normal-mode native respawn never claims, so it gets none.
     */
    public static void claim(MinecraftServer server, UUID player, UUID round, int life) {
        mark(server, player, round, life).ifPresent(m -> MARKS.get(server).put(player, new Mark(m.round, m.life, m.at, true)));
    }

    private static Optional<Mark> mark(MinecraftServer server, UUID player, UUID round, int life) {
        var marks = MARKS.get(server);
        var mark = marks == null ? null : marks.get(player);
        return mark != null && mark.round.equals(round) && mark.life == life - 1 ? Optional.of(mark) : Optional.empty();
    }

    public static boolean is(ItemStack stack) {
        return !stack.isEmpty() && stack.is(Items.COMPASS)
                && stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag().contains(KEY);
    }

    /** Server thread, every tick: grant the compass once the revived life has landed. */
    public static void tick(MinecraftServer server, RoundSnapshot round) {
        var marks = MARKS.get(server);
        if (marks == null) return;
        marks.values().removeIf(mark -> round == null || !mark.round.equals(round.roundId()));
        if (round == null) return;
        for (var player : server.getPlayerList().getPlayers()) {
            var participant = round.participants().get(player.getUUID());
            if (participant == null || participant.role() != ParticipantRole.HUMAN_ACTIVE || !PlayerProfiles.verifiedRoundBody(player)) continue;
            var mark = mark(server, player.getUUID(), round.roundId(), participant.lifeSequence());
            if (mark.isEmpty() || !mark.get().claimed) continue;
            marks.remove(player.getUUID());
            // Landing within reach of the spot: nothing to find the way to, and nothing to say.
            if (near(player, mark.get().at)) continue;
            player.getInventory().add(stack(player.getName().getString(), mark.get().at));
            player.inventoryMenu.broadcastChanges();
        }
    }

    /** Where it points and how far, on the action bar while held. */
    public static Optional<String> heldHint(ServerPlayer player, ItemStack stack) {
        var at = target(stack);
        if (at.isEmpty()) return Optional.empty();
        var spot = at.get();
        String where = place(player.level().getServer(), spot);
        if (!spot.dimension().equals(player.level().dimension())) return Optional.of(where + " · 不在当前维度");
        double dx = spot.pos().getX() + .5 - player.getX(), dz = spot.pos().getZ() + .5 - player.getZ();
        String hint = where + " · 距离 " + Notices.key(Math.round(Math.sqrt(dx * dx + dz * dz))) + " 格";
        // The distance is horizontal like the needle, which cannot tell a deep cave or a cliff top from the spot;
        // a height gap beyond REACHED says which way to go.
        int dy = spot.pos().getY() - player.getBlockY();
        if (Math.abs(dy) > REACHED) hint += " · " + (dy < 0 ? "下方 " : "上方 ") + Notices.key(Math.abs(dy)) + " 格";
        return Optional.of(hint);
    }

    /** Named for its owner: anyone may end up holding it, and a player may carry several from different deaths. */
    static ItemStack stack(String owner, GlobalPos at) {
        var stack = new ItemStack(Items.COMPASS);
        // A lodestone compass's own name would win over ITEM_NAME, so the name is a non-italic custom name.
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(owner + " 的遗落之地").withStyle(Style.EMPTY.withItalic(false)));
        stack.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(at), false));
        var tag = new CompoundTag();
        tag.put(KEY, new CompoundTag());
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return ItemText.lore(stack, "指向 " + Notices.key(owner) + " 倒下的地方");
    }

    /**
     * Where a 遗落之地 compass points; empty for any other stack. The needle's own target, so a compass someone rebinds
     * to a lodestone reports the lodestone the needle now follows.
     */
    public static Optional<GlobalPos> target(ItemStack stack) {
        if (!is(stack)) return Optional.empty();
        var tracker = stack.get(DataComponents.LODESTONE_TRACKER);
        return tracker == null ? Optional.empty() : tracker.target();
    }

    private static boolean near(ServerPlayer player, GlobalPos at) {
        return at.dimension().equals(player.level().dimension())
                && player.position().distanceToSqr(net.minecraft.world.phys.Vec3.atBottomCenterOf(at.pos())) <= REACHED * REACHED;
    }

    /** "下界 **x y z**": the round's dimensions by their vanilla names. */
    private static String place(MinecraftServer server, GlobalPos at) {
        var level = server.getLevel(at.dimension());
        var dimension = level == null ? null : RoundWorldBundle.semanticDimension(level);
        String name = Level.NETHER.equals(dimension) ? "下界" : Level.END.equals(dimension) ? "末地"
                : Level.OVERWORLD.equals(dimension) ? "主世界" : "未知维度";
        var p = at.pos();
        return name + " " + Notices.key(p.getX() + " " + p.getY() + " " + p.getZ());
    }
}
