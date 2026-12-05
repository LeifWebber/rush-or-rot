package dev.hardrush.protection;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.Cushion;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fixed allowlist of interactive lobby decoration that stays usable inside a sealed level: doors, buttons,
 * levers, redstone lamps, beds, seats and the like. Only state changes of the same block are let through; replacing,
 * placing or breaking any block remains refused. What a click on them may do is decided in
 * {@link ProtectionRuntime#interactiveClick} and {@link ProtectionRuntime#interactiveEntityClick}.
 */
public final class LobbyInteractive {
    private LobbyInteractive() {}

    /** Blocks whose own state may change in a protected level (player input, redstone, entities stepping on them). */
    public static boolean propagates(BlockState state) {
        // A bed's OCCUPIED flag is how vanilla keeps a second sleeper out and frees the bed again on waking.
        if (manual(state) || bed(state)) return true;
        Block block = state.getBlock();
        return state.is(BlockTags.PRESSURE_PLATES) || block instanceof CopperBulbBlock
                || block == Blocks.REDSTONE_WIRE || block == Blocks.REPEATER || block == Blocks.COMPARATOR
                || block == Blocks.REDSTONE_LAMP || block == Blocks.REDSTONE_TORCH || block == Blocks.REDSTONE_WALL_TORCH
                || block == Blocks.TARGET || block == Blocks.DAYLIGHT_DETECTOR
                || block == Blocks.TRIPWIRE || block == Blocks.TRIPWIRE_HOOK;
    }

    /**
     * Blocks a player may operate with a plain right click. Iron doors and trapdoors are included on purpose:
     * vanilla ignores hand clicks on them, so letting the click through has no effect.
     */
    public static boolean manual(BlockState state) {
        Block block = state.getBlock();
        return state.is(BlockTags.DOORS) || state.is(BlockTags.TRAPDOORS) || state.is(BlockTags.FENCE_GATES)
                || state.is(BlockTags.BUTTONS) || block == Blocks.LEVER || block == Blocks.NOTE_BLOCK || block == Blocks.BELL;
    }

    /**
     * Beds of every kind (straw beds too): a plain right click lies down, if {@link SeatAccess} lets the player. The
     * camp's own bed rule ({@code CampSleep}) makes that possible at any hour without setting a respawn point.
     */
    public static boolean bed(BlockState state) { return state.getBlock() instanceof AbstractBedBlock; }

    /**
     * Entities a plain right click sits on, as in vanilla: cushions, boats and rafts (chest ones too: their chest stays
     * shut, see {@code ProtectionContainerVehicleMixin}) and the plain minecart. A chest minecart is no seat (vanilla only
     * opens it), nor anything else: leash knots, armor stands, mannequins, item frames. Nor is a chest boat somebody
     * already sits in: vanilla turns that click into opening its chest.
     */
    public static boolean seat(Entity entity) {
        if (entity instanceof AbstractChestBoat) return !entity.isVehicle();
        return entity instanceof Cushion || entity instanceof AbstractBoat || entity.getType() == EntityTypes.MINECART;
    }

    /**
     * Whether a right click holding {@code held} on a seat would do nothing but sit: vanilla's {@code Entity.interact}
     * ties a boat to a held lead and cuts every leash on it with shears before it ever seats anyone.
     */
    public static boolean seatsWith(ItemStack held) { return !held.is(Items.LEAD) && !held.is(Items.SHEARS); }
}
