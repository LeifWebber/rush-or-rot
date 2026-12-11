package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.Box;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pack tiles → world, one tile per call so installs can spread over ticks; callers go in {@link TileKey#ORDER}
 * ({@link PackContents} already iterates that way) so lower layers stand before what rests on them. Tiles must be
 * upgraded and sanitized already ({@link PackTiles#upgrade}, {@link TileSanitizer}); chunks must be loaded.
 */
public final class PackPlacer {
    private static final Logger LOGGER = LoggerFactory.getLogger(PackPlacer.class);

    /**
     * Copy exact states: tell clients, but skip neighbour shape updates, which would pop a door half whose partner
     * sits in a tile not placed yet.
     */
    public static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    private PackPlacer() {}

    /**
     * Places {@code tile} at its origin. Content outside {@code bounds} is skipped: a read pack only guarantees that
     * tiles intersect the bounds. Returns every entity it spawned, riders included: an entity stands at its own
     * {@code pos}, which may lie outside the bounds while the cell it was cut by is inside, so only this list finds them
     * all ({@link PlanWorldChecks#reconcile}).
     */
    public static List<Entity> place(ServerLevel level, TileKey key, CompoundTag tile, Box bounds) {
        var template = PackTiles.load(level.registryAccess().lookupOrThrow(Registries.BLOCK), tile);
        var origin = new BlockPos(key.originX(), key.originY(), key.originZ());
        var box = new BoundingBox(bounds.min().x(), bounds.min().y(), bounds.min().z(), bounds.max().x(), bounds.max().y(), bounds.max().z());
        // The template would load each entity without its passengers (StructureTemplate.placeEntities uses the
        // non-recursive EntityType.create), so entities are placed below instead.
        var settings = new StructurePlaceSettings().setKnownShape(true).setIgnoreEntities(true).setBoundingBox(box);
        template.placeInWorld(level, origin, origin, settings, level.getRandom(), FLAGS);
        return placeEntities(level, origin, tile, box);
    }

    /**
     * What {@code StructureTemplate.placeEntities} does without mirror or rotation, except that passengers come along
     * (issue 158): position from the template, no {@code UUID} (a fresh one each time), {@code block_pos} where the
     * entity hangs. Passengers stand at their vehicle's spot until it first positions them; their saved {@code Pos}
     * is the captured world's.
     */
    private static List<Entity> placeEntities(ServerLevel level, BlockPos origin, CompoundTag tile, BoundingBox box) {
        var placed = new ArrayList<Entity>();
        for (var element : tile.getListOrEmpty("entities")) {
            if (!(element instanceof CompoundTag entry)) continue;
            var nbt = entry.getCompound("nbt").orElse(null);
            if (nbt == null) continue;
            var blockPosTag = entry.getListOrEmpty("blockPos");
            var blockPos = new BlockPos(blockPosTag.getIntOr(0, 0), blockPosTag.getIntOr(1, 0), blockPosTag.getIntOr(2, 0)).offset(origin);
            if (!box.isInside(blockPos)) continue;
            var posTag = entry.getListOrEmpty("pos");
            double x = posTag.getDoubleOr(0, 0) + origin.getX(), y = posTag.getDoubleOr(1, 0) + origin.getY(), z = posTag.getDoubleOr(2, 0) + origin.getZ();
            var tag = nbt.copy();
            at(tag, origin, x, y, z);
            if (tag.contains("block_pos")) tag.store("block_pos", BlockPos.CODEC, blockPos);
            try {
                var entity = EntityType.loadEntityRecursive(tag, level, new EntitySpawnRequest(EntitySpawnReason.STRUCTURE, false), e -> e);
                if (entity == null) continue;
                entity.snapTo(x, y, z, entity.getYRot(), entity.getXRot());
                entity.setYBodyRot(entity.getYRot());
                entity.setYHeadRot(entity.getYRot());
                level.addFreshEntityWithPassengers(entity);
                entity.getSelfAndPassengers().forEach(placed::add);
            } catch (RuntimeException e) {
                // As the template does: one entity that fails to load does not stop the rest.
                LOGGER.warn("大厅包里的实体 {} 放置失败", tag.getStringOr("id", "?"), e);
            }
        }
        return placed;
    }

    /**
     * Moves {@code nbt} and every passenger under it to one spot, with no {@code UUID}; a leash tied to a block goes
     * from the tile-relative cell {@link PackCapture} wrote back to a world cell.
     */
    private static void at(CompoundTag nbt, BlockPos origin, double x, double y, double z) {
        var pos = new ListTag();
        pos.add(DoubleTag.valueOf(x));
        pos.add(DoubleTag.valueOf(y));
        pos.add(DoubleTag.valueOf(z));
        nbt.put("Pos", pos);
        nbt.remove("UUID");
        if (nbt.get("leash") instanceof IntArrayTag leash && leash.size() == 3) {
            var at = leash.getAsIntArray();
            nbt.putIntArray("leash", new int[] {at[0] + origin.getX(), at[1] + origin.getY(), at[2] + origin.getZ()});
        }
        for (var rider : nbt.getListOrEmpty("Passengers")) if (rider instanceof CompoundTag r) at(r, origin, x, y, z);
    }
}
