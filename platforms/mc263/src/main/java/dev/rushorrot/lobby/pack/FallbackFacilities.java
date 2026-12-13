package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RotationSegment;

/**
 * Stand-ins for required functions a pack lacks (design 10.4), placed in a lobby that is still being installed: the
 * dimension is not the protected lobby yet, so blocks are written directly. Clicks get a lectern, paging a written oak
 * sign, roles and the merchant only a model point, vaults a vault block, all beside the first central landing; the
 * trader a model point beside the first altar landing (design 流浪商人与绿宝石 6, {@link FallbackSites#trader}); the
 * locker gets an ender chest beside the vaults, one wherever they stand apart (design 寄存柜 6, {@link FallbackSites#lockers}).
 * The trader and the locker go beside the central landing instead when there is no room where they belong, and
 * {@link #notice} tells it.
 */
public final class FallbackFacilities {
    /** What was added, for the effective plan, and where each function's stand-in went, for the operators' notice. */
    public record Placed(List<Trigger> triggers, List<Model> models, List<Site> sites) {
        public static final Placed NONE = new Placed(List.of(), List.of(), List.of());
        public Placed { triggers = List.copyOf(triggers); models = List.copyOf(models); sites = List.copyOf(sites); }

        /** The functions that got a stand-in, in the order they were missing. */
        public List<LobbyFunction> functions() { return sites.stream().map(Site::function).toList(); }
    }

    /**
     * Where {@code function}'s stand-in went. A locker spread over several vaults is told once: they all go beside the
     * vaults, or a single one beside the central landing ({@link FallbackSites#lockers}).
     */
    public record Site(LobbyFunction function, FallbackSites.Beside beside) {}

    private FallbackFacilities() {}

    /**
     * Places a stand-in for each of {@code missing}, in order, then the trader beside the altar landing, the locker
     * last: its ender chests go beside the vaults, stand-ins among them. Throws when one finds no room.
     */
    public static Placed place(ServerLevel level, LobbyPlan plan, List<LobbyFunction> missing) {
        if (missing.isEmpty()) return Placed.NONE;
        var central = LandingRules.candidates(plan, Landing.CENTRAL);
        if (central.isEmpty()) throw new IllegalStateException("大厅缺少中央落点，无法放置临时设施");
        var center = central.getFirst();
        var taken = new ArrayList<Cell>();
        var triggers = new ArrayList<Trigger>();
        var models = new ArrayList<Model>();
        var beside = new EnumMap<LobbyFunction, FallbackSites.Beside>(LobbyFunction.class);
        for (var f : missing) {
            if (f.fallback() == Fallback.ENDER_CHEST || f.fallback() == Fallback.ALTAR_MODEL) continue;
            beside.put(f, FallbackSites.Beside.CENTRAL);
            var cell = FallbackSites.find(plan, center, taken, c -> free(level, c))
                    .orElseThrow(() -> new IllegalStateException("中央落点旁找不到放【" + f.displayName() + "】临时设施的空地"));
            taken.add(cell);
            float yaw = FallbackSites.facing(cell, center);
            var pos = new BlockPos(cell.x(), cell.y(), cell.z());
            var anchor = new Point(cell.x() + .5, cell.y() + 1, cell.z() + .5, yaw);
            switch (f.fallback()) {
                case LECTERN -> {
                    put(level, pos, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.fromYRot(yaw)));
                    triggers.add(new Trigger(f, cell, "minecraft:lectern", anchor));
                }
                case SIGN -> {
                    put(level, pos, Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, RotationSegment.convertToSegment(yaw)));
                    write(level, pos, f.displayName());
                    triggers.add(new Trigger(f, cell, "minecraft:oak_sign", anchor));
                }
                case VAULT -> {
                    put(level, pos, Blocks.VAULT.defaultBlockState().setValue(VaultBlock.FACING, Direction.fromYRot(yaw))
                            .setValue(VaultBlock.OMINOUS, f == LobbyFunction.OMINOUS_VAULT));
                    triggers.add(new Trigger(f, cell, "minecraft:vault", anchor));
                }
                case MODEL -> models.add(new Model(f, new Point(cell.x() + .5, cell.y(), cell.z() + .5, yaw)));
                case ENDER_CHEST, ALTAR_MODEL, NONE -> throw new IllegalArgumentException("【" + f.displayName() + "】没有中央落点旁的临时设施");
            }
        }
        for (var f : missing) {
            if (f.fallback() != Fallback.ALTAR_MODEL) continue;
            var site = FallbackSites.trader(plan.withAdditions(triggers, models), center, taken, c -> free(level, c))
                    .orElseThrow(() -> new IllegalStateException("祭坛落点和中央落点旁都找不到放【" + f.displayName() + "】临时设施的空地"));
            var cell = site.cell();
            taken.add(cell);
            beside.put(f, site.beside());
            models.add(new Model(f, new Point(cell.x() + .5, cell.y(), cell.z() + .5, site.yaw())));
        }
        for (var f : missing) {
            if (f.fallback() != Fallback.ENDER_CHEST) continue;
            var sites = FallbackSites.lockers(plan.withAdditions(triggers, models), center, taken, c -> free(level, c));
            if (sites.isEmpty()) throw new IllegalStateException("宝库和中央落点旁都找不到放【" + f.displayName() + "】临时设施的空地");
            beside.put(f, sites.getFirst().beside());
            for (var site : sites) {
                var cell = site.cell();
                taken.add(cell);
                put(level, new BlockPos(cell.x(), cell.y(), cell.z()),
                        Blocks.ENDER_CHEST.defaultBlockState().setValue(EnderChestBlock.FACING, Direction.fromYRot(site.yaw())));
                triggers.add(new Trigger(f, cell, "minecraft:ender_chest", new Point(cell.x() + .5, cell.y() + 1, cell.z() + .5, site.yaw())));
            }
        }
        return new Placed(triggers, models, missing.stream().map(f -> new Site(f, beside.get(f))).toList());
    }

    /**
     * What the operators are told was added, and where each stand-in actually went. One that found no room where its
     * function belongs (the locker beside the vaults, the trader beside the altar) and went beside the central landing
     * instead says so, so the operators know where to look and that the pack would rather have its own.
     */
    public static String notice(Placed placed) {
        var names = String.join("、", placed.functions().stream().map(LobbyFunction::displayName).toList());
        var places = placed.sites().stream().map(Site::beside).distinct().toList();
        String where;
        if (places.size() == 1) where = "已在" + place(places.getFirst()) + "放置临时设施";
        else {
            var each = new ArrayList<>(placed.sites().stream().filter(s -> s.beside() != FallbackSites.Beside.CENTRAL)
                    .map(s -> s.function().displayName() + "在" + place(s.beside())).toList());
            if (places.contains(FallbackSites.Beside.CENTRAL)) each.add("其余在" + place(FallbackSites.Beside.CENTRAL));
            where = "已放置临时设施：" + String.join("，", each);
        }
        var astray = placed.sites().stream().filter(s -> s.beside() != preferred(s.function()))
                .map(s -> place(preferred(s.function())) + "没有空地，可在工坊草稿里补上" + s.function().displayName()).toList();
        return "大厅包缺少：" + names + "，" + where + (astray.isEmpty() ? "" : "（" + String.join("；", astray) + "）");
    }

    /** Where {@code f}'s stand-in goes when there is room. */
    private static FallbackSites.Beside preferred(LobbyFunction f) {
        return switch (f.fallback()) {
            case ENDER_CHEST -> FallbackSites.Beside.VAULTS;
            case ALTAR_MODEL -> FallbackSites.Beside.ALTAR;
            default -> FallbackSites.Beside.CENTRAL;
        };
    }

    /** {@code beside} as the notice says it. */
    private static String place(FallbackSites.Beside beside) {
        return switch (beside) {
            case VAULTS -> "宝库旁";
            case ALTAR -> "复生祭坛旁";
            case CENTRAL -> "中央落点旁";
        };
    }

    /** The stand-in's own block and the one above are air, and it rests on a full block. */
    private static boolean free(ServerLevel level, Cell c) {
        var pos = new BlockPos(c.x(), c.y(), c.z());
        return level.getBlockState(pos).isAir() && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(pos.below()).isCollisionShapeFullBlock(level, pos.below());
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.setBlock(pos, state, Block.UPDATE_ALL)) throw new IllegalStateException("临时设施放置失败：" + pos.toShortString());
    }

    /** A sign facing the landing, naming its function on the front; waxed, so nobody edits it. */
    private static void write(ServerLevel level, BlockPos pos, String name) {
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) throw new IllegalStateException("临时告示牌缺少方块实体：" + pos.toShortString());
        List<Component> lines = List.of(Component.empty(), Component.literal(name), Component.literal("右键翻页"), Component.empty());
        sign.setText(new SignText(lines, lines, DyeColor.BLACK, false), SignTextSlot.FRONT);
        sign.setWaxed(true);
    }
}
