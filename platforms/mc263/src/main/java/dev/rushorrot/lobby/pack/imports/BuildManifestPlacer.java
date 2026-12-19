package dev.rushorrot.lobby.pack.imports;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.BuildManifest;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.ZoneShape;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.PackPlacer;
import dev.rushorrot.lobby.pack.StandData;
import dev.rushorrot.lobby.pack.TileKey;
import dev.rushorrot.protection.LobbyInteractive;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;

/**
 * What a building manifest does to the world once the building's tiles are placed (design “建筑清单与大厅包构建” 1.2–1.4).
 * Chunks must be loaded; the import keeps every manifest position over the building so they are.
 */
public final class BuildManifestPlacer {
    private BuildManifestPlacer() {}

    /** What {@link #apply} did, for the completion notice; {@code issues} are the sign and seat entries it skipped. */
    public record Applied(int markers, int signs, List<ImportIssue> issues) {
        public Applied { issues = List.copyOf(issues); }
    }

    /**
     * Recomputes the shape of every block {@code tile} placed (its {@code blocks} list, inside {@code bounds}) from its
     * neighbours, as {@code StructureTemplate.placeInWorld} does without {@code knownShape}:
     * {@link Block#updateFromNeighbourShapes}, written back only when it differs, with that method's flags (the placing
     * flags without neighbour updates, which equal {@link PackPlacer#FLAGS}). Run after every tile is placed, a door or bed
     * half always finds its partner. Blocks already in the world are never touched, even between the placed ones: a
     * paste must not rewrite a builder's deliberate states. Unlike vanilla it sends no neighbour block updates
     * ({@code updateNeighborsAt}), so redstone keeps the power the file stored and nothing starts falling. Returns how
     * many placed blocks lost their support and became air.
     */
    public static int updateShapes(ServerLevel level, TileKey key, CompoundTag tile, Box bounds) {
        int removed = 0;
        var pos = new BlockPos.MutableBlockPos();
        for (var tag : tile.getListOrEmpty("blocks")) {
            if (!(tag instanceof CompoundTag block)) continue;
            var local = block.getListOrEmpty("pos");
            int x = key.originX() + local.getIntOr(0, 0), y = key.originY() + local.getIntOr(1, 0), z = key.originZ() + local.getIntOr(2, 0);
            if (!bounds.contains(new Cell(x, y, z)) || y < level.getMinY() || y > level.getMaxY()) continue;
            pos.set(x, y, z);
            var state = level.getBlockState(pos);
            if (state.isAir()) continue;
            var updated = Block.updateFromNeighbourShapes(state, level, pos);
            if (updated == state) continue;
            level.setBlock(pos, updated, PackPlacer.FLAGS);
            if (updated.isAir()) removed++;
        }
        return removed;
    }

    /**
     * Why the manifest's biome cannot be painted here: this server has no such biome (a typo, or a datapack's that
     * is not loaded). Empty without a declared biome. Checked before anything is placed, like the height.
     */
    public static Optional<String> biomeProblem(ServerLevel level, BuildManifest manifest) {
        var biome = manifest.environment() == null ? null : manifest.environment().biome();
        if (biome == null) return Optional.empty();
        var id = Identifier.tryParse(biome);
        if (id != null && level.registryAccess().lookupOrThrow(Registries.BIOME).get(id).isPresent()) return Optional.empty();
        return Optional.of("environment.biome 的 " + biome + " 不是本服务端已知的群系");
    }

    /**
     * Spawns the manifest's markers and writes its signs, the building's minimum corner at {@code placedMin}. A seat
     * ({@code "as": "seat"}) binds the bed in its cell with a marker, or else tags the seat entity standing in it (seat
     * entities carry their function themselves, issue #160); a cell with neither is an issue.
     */
    public static Applied apply(ServerLevel level, BuildManifest manifest, Cell placedMin) {
        var issues = new ArrayList<ImportIssue>();
        int markers = 0;
        for (int i = 0; i < manifest.markers().size(); i++) {
            var marker = manifest.markers().get(i);
            var at = manifest.toWorld(marker.at(), placedMin);
            var spec = marker.spec();
            switch (spec.binding()) {
                case POINT, MODEL -> {
                    var stand = MarkerStands.spawn(level, spec, at.x() + .5, at.y(), at.z() + .5, marker.yaw());
                    // A person stand's settings (design 自定义假人 6.4) go on its marker, as the workshop's dialog puts them.
                    if (marker.configured()) {
                        new StandData(marker.style(), marker.who(), marker.detail()).writeTo(stand);
                        MarkerStands.restyle(stand, spec);
                    }
                }
                // A box's marker stands on the bottom centre; a flood's on the floor block it names.
                case ZONE -> MarkerStands.spawn(level, spec, at.x() + .5, at.y() + (spec.shape() == ZoneShape.FLOOD ? 1 : 0), at.z() + .5, marker.yaw());
                case CLICK, BLOCK, TEXT -> MarkerStands.spawnOn(level, spec, pos(at), marker.yaw());
                case SEAT -> {
                    if (!seat(level, spec, at, marker.yaw())) {
                        issues.add(new ImportIssue(ImportIssue.Kind.NOT_A_SEAT, "建筑清单" + BuildManifest.describeMarker(i, spec.function())
                                + " " + BuildManifest.cell(marker.at()) + " 处没有床，也没有未绑定的坐垫、船或普通矿车，席位已跳过", at, marker.at()));
                        continue;
                    }
                }
            }
            markers++;
        }
        int written = 0;
        for (int i = 0; i < manifest.signs().size(); i++) {
            var sign = manifest.signs().get(i);
            var world = manifest.toWorld(sign.at(), placedMin);
            if (!(level.getBlockEntity(pos(world)) instanceof SignBlockEntity entity)) {
                issues.add(new ImportIssue(ImportIssue.Kind.NOT_A_SIGN,
                        "建筑清单" + BuildManifest.describeSign(i) + " " + BuildManifest.cell(sign.at()) + " 处不是告示牌，已跳过", world, sign.at()));
                continue;
            }
            write(entity, SignTextSlot.FRONT, sign.front());
            write(entity, SignTextSlot.BACK, sign.back());
            written++;
        }
        return new Applied(markers, written, issues);
    }

    /** A seat at {@code at}: a marker on its bed's head, or the function's tag on the unbound seat entity standing in that cell. */
    private static boolean seat(ServerLevel level, dev.rushorrot.core.lobby.plan.MarkerSpec spec, Cell at, float yaw) {
        var pos = pos(at);
        var state = level.getBlockState(pos);
        if (LobbyInteractive.bed(state)) {
            MarkerStands.spawnOn(level, spec, LobbyInteractive.bedHead(state, pos), yaw);
            return true;
        }
        var seat = level.getEntities((Entity) null, new AABB(pos), e -> LobbyInteractive.seatType(e) && e.blockPosition().equals(pos)
                && e.entityTags().stream().noneMatch(t -> t.startsWith(MarkerTags.PREFIX))).stream().findFirst();
        seat.ifPresent(e -> e.addTag(MarkerTags.FUNCTION + spec.function().id()));
        return seat.isPresent();
    }

    /**
     * Plain literal lines (no JSON, no click events), the side's colour and glow kept; the sign is not waxed.
     * {@code setText} marks the block entity changed and sends it to clients.
     */
    private static void write(SignBlockEntity sign, SignTextSlot slot, List<String> lines) {
        if (lines == null) return;
        var old = sign.getText(slot);
        var messages = new ArrayList<Component>();
        for (int i = 0; i < SignText.LINES; i++) messages.add(Component.literal(i < lines.size() ? lines.get(i) : ""));
        sign.setText(new SignText(messages, messages, old.getColor(), old.hasGlowingText()), slot);
    }

    private static BlockPos pos(Cell c) { return new BlockPos(c.x(), c.y(), c.z()); }
}
