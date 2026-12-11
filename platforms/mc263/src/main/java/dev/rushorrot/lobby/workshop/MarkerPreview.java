package dev.rushorrot.lobby.workshop;

import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.player.PlayerProfiles;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Where a held point or model marker would stand: every {@link #PERIOD} ticks, a small ring of dust at the spot the
 * builder's crosshair would place it ({@link MarkerStands#placement}: a block's centre, an edge or a corner), sent to
 * that builder alone. Yellow like a placed point marker ({@link MarkerView}) when vanilla would place it there, red
 * when the stand's box is blocked, so a builder sees which of the three a click picks before clicking.
 */
final class MarkerPreview {
    static final int PERIOD = 4;
    private static final int FREE = 0xFFDD55, BLOCKED = 0xFF3333;
    private static final double RADIUS = .25;
    private static final int RING = 8;

    void tick(Workshop workshop, long tick) {
        if (tick % PERIOD != 0) return;
        for (var player : workshop.server().getPlayerList().getPlayers()) {
            if (workshop.buildingIn(player).isEmpty() || !PlayerProfiles.building(player) || !player.mayBuild()) continue;
            var hand = held(player);
            if (hand != null) show(player, hand);
        }
    }

    /** The hand vanilla would place from: the main hand, or the off hand behind an empty main hand. */
    private static InteractionHand held(ServerPlayer player) {
        if (standing(player.getMainHandItem())) return InteractionHand.MAIN_HAND;
        return player.getMainHandItem().isEmpty() && standing(player.getOffhandItem()) ? InteractionHand.OFF_HAND : null;
    }
    private static boolean standing(ItemStack stack) {
        return MarkerStands.spec(stack).filter(spec -> MarkerStands.standing(spec.binding())).isPresent();
    }

    private static void show(ServerPlayer player, InteractionHand hand) {
        if (!(player.pick(player.blockInteractionRange(), 1f, false) instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK || hit.getDirection() == Direction.DOWN) return;
        var level = (ServerLevel) player.level();
        var stack = player.getItemInHand(hand);
        // The same cell and box vanilla's ArmorStandItem.useOn works out, at the spot the placement mixin moves it to.
        var cell = new BlockPlaceContext(player, hand, stack, hit).getClickedPos();
        var spot = MarkerStands.placement(stack, hit.getDirection(), hit.getLocation(), Vec3.atBottomCenterOf(cell));
        var box = EntityTypes.ARMOR_STAND.getDimensions().makeBoundingBox(spot.x, spot.y, spot.z);
        boolean free = level.noCollision(null, box) && level.getEntities(null, box).isEmpty();
        var dust = new DustParticleOptions(free ? FREE : BLOCKED, .6f);
        for (int i = 0; i < RING; i++) {
            double angle = Math.PI * 2 * i / RING;
            level.sendParticles(player, dust, true, false, spot.x + Math.cos(angle) * RADIUS, spot.y + .05,
                    spot.z + Math.sin(angle) * RADIUS, 1, 0, 0, 0, 0);
        }
    }
}
