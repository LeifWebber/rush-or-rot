package dev.hardrush.lobby.workshop;

import com.mojang.logging.LogUtils;
import dev.hardrush.HardRushProperties;
import dev.hardrush.core.lobby.plan.Binding;
import dev.hardrush.core.lobby.plan.Box;
import dev.hardrush.core.lobby.plan.Cell;
import dev.hardrush.core.lobby.plan.LobbyFunction;
import dev.hardrush.core.lobby.plan.LobbyPlan;
import dev.hardrush.core.lobby.plan.MarkerSpec;
import dev.hardrush.core.lobby.plan.Model;
import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.lobby.plan.Severity;
import dev.hardrush.core.lobby.plan.TextSlot;
import dev.hardrush.core.lobby.plan.Trigger;
import dev.hardrush.gametest.TestProperties;
import dev.hardrush.gametest.TestTeardown;
import dev.hardrush.lobby.pack.ChunkWarmup;
import dev.hardrush.lobby.pack.LobbyInstall;
import dev.hardrush.lobby.pack.LobbyPlanJson;
import dev.hardrush.lobby.pack.MarkerScan;
import dev.hardrush.lobby.pack.MarkerStands;
import dev.hardrush.lobby.pack.PackBuild;
import dev.hardrush.lobby.pack.PackException;
import dev.hardrush.lobby.pack.PackLimits;
import dev.hardrush.lobby.pack.PreparedPack;
import dev.hardrush.lobby.pack.SanitizeMode;
import dev.hardrush.world.LobbyDimension;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import org.slf4j.Logger;
import xyz.nucleoid.fantasy.RuntimeLevelHandle;

/**
 * Edits the built-in default lobby ({@code default.hrlobby}) the way the workshop would, without a player: the shipped
 * pack is imported into a throwaway void dimension exactly as a draft made from it ({@link DraftImport#pack}), the
 * {@link #edit} below changes blocks and places marker armor stands in that world, and the same {@link PackBuild}
 * that publishing runs scans, checks and captures the draft's range. Any acceptance error fails the run; so does a
 * scanned plan that differs from what {@link #edit} says it should be, so nothing else drifts. Without errors the pack
 * is written as the next version to the path in {@link TestProperties#DEFAULT_LOBBY_EDIT}, read back as an install
 * would, and is meant to replace {@code platforms/mc263/src/main/resources/hardrush/lobby/default.hrlobby}:
 *
 * <pre>JAVA_TOOL_OPTIONS=-Dhardrush.test.defaultLobbyEdit=$PWD/platforms/mc263/src/main/resources/hardrush/lobby/default.hrlobby \
 *     python3 scripts/gametest.py 'default_lobby_edit_game_test*'</pre>
 *
 * Then name the new version in {@code hardrush/lobby/bundled.txt} ({@code default.hrlobby default-v<N>.hrlobby}).
 * Inert (passes at once) without the property, so the baseline only compiles it. For the next change to the default
 * lobby, replace {@link #edit}; it refuses to run twice over its own result.
 */
public final class DefaultLobbyEditGameTest {
    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * The archive (档案区) on the lawn south of the west pavilion, its statues facing north toward the viewing strip at
     * z 6..8: five stands, the middle highest and each pair outward one block lower (a stand's feet need a full block
     * under them, so the steps are whole blocks). The middle stand's top is chiseled stone bricks like the podium's.
     */
    static final List<Point> ARCHIVE_SLOTS = List.of(
            new Point(-24.5, 65, 9.5, 180), new Point(-21.5, 66, 9.5, 180), new Point(-18.5, 67, 9.5, 180),
            new Point(-15.5, 66, 9.5, 180), new Point(-12.5, 65, 9.5, 180));
    /** Stone buttons on the north face of the middle stand's neighbours; the title sign hangs on the stand between. */
    static final BlockPos ARCHIVE_PREV = new BlockPos(-20, 65, 8);
    static final BlockPos ARCHIVE_NEXT = new BlockPos(-18, 65, 8);
    static final BlockPos ARCHIVE_TITLE = new BlockPos(-19, 65, 8);
    /** The round list's lectern, its reading side to the south, toward the viewing strip. */
    static final BlockPos ARCHIVE_INDEX = new BlockPos(-19, 65, 5);

    /**
     * The change itself, in the draft's world: returns the plan the scan must then find. Replace this for the next
     * edit of the default lobby.
     */
    static LobbyPlan edit(ServerLevel level, LobbyPlan before) {
        for (var f : List.of(LobbyFunction.ARCHIVE_SLOT, LobbyFunction.ARCHIVE_PREV, LobbyFunction.ARCHIVE_NEXT,
                LobbyFunction.ARCHIVE_INDEX, LobbyFunction.ARCHIVE_TITLE))
            if (before.count(f) > 0) throw new IllegalStateException("默认大厅已经有档案区了：这一步编辑已经做过");
        var stone = Blocks.STONE_BRICKS.defaultBlockState();
        var andesite = Blocks.POLISHED_ANDESITE.defaultBlockState();
        // The stands, west to east: flush paving, a block, two blocks (chiseled on top), a block, flush paving.
        put(level, new BlockPos(-25, 64, 9), andesite, Blocks.GRASS_BLOCK);
        put(level, new BlockPos(-22, 65, 9), stone, Blocks.AIR);
        put(level, new BlockPos(-19, 65, 9), stone, Blocks.AIR);
        put(level, new BlockPos(-19, 66, 9), Blocks.CHISELED_STONE_BRICKS.defaultBlockState(), Blocks.AIR);
        put(level, new BlockPos(-16, 65, 9), stone, Blocks.AIR);
        put(level, new BlockPos(-13, 64, 9), andesite, Blocks.GRASS_BLOCK);
        // The buttons' and the sign's walls, then what hangs on their north faces.
        put(level, ARCHIVE_PREV.south(), stone, Blocks.AIR);
        put(level, ARCHIVE_NEXT.south(), stone, Blocks.AIR);
        var button = Blocks.STONE_BUTTON.defaultBlockState().setValue(ButtonBlock.FACE, AttachFace.WALL).setValue(ButtonBlock.FACING, Direction.NORTH);
        put(level, ARCHIVE_PREV, button, Blocks.AIR);
        put(level, ARCHIVE_NEXT, button, Blocks.AIR);
        put(level, ARCHIVE_TITLE, Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.NORTH), Blocks.AIR);
        put(level, ARCHIVE_INDEX, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.FACING, Direction.SOUTH), Blocks.AIR);

        for (var slot : ARCHIVE_SLOTS)
            MarkerStands.spawn(level, MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT), slot.x(), slot.y(), slot.z(), slot.yaw());
        var added = new ArrayList<Trigger>();
        added.add(bind(level, LobbyFunction.ARCHIVE_PREV, ARCHIVE_PREV, 180));
        added.add(bind(level, LobbyFunction.ARCHIVE_NEXT, ARCHIVE_NEXT, 180));
        added.add(bind(level, LobbyFunction.ARCHIVE_INDEX, ARCHIVE_INDEX, 0));
        var spec = MarkerSpec.simple(LobbyFunction.ARCHIVE_TITLE, Binding.TEXT);
        MarkerStands.spawnOn(level, spec, ARCHIVE_TITLE, 180);
        var title = new TextSlot(LobbyFunction.ARCHIVE_TITLE, cell(ARCHIVE_TITLE), anchor(ARCHIVE_TITLE, 180));

        // The scan lists markers by position (y, z, x). Every click marker of this pack sits right above its block,
        // where its anchor is too, so sorting by anchor puts the new triggers where the scan will find them. The
        // status sign's marker is one block lower than the title's, so the title comes last; the stands go by height.
        var triggers = new ArrayList<>(before.triggers());
        triggers.addAll(added);
        triggers.sort(Comparator.<Trigger>comparingDouble(t -> t.anchor().y()).thenComparingDouble(t -> t.anchor().z())
                .thenComparingDouble(t -> t.anchor().x()));
        var texts = new ArrayList<>(before.texts());
        texts.add(title);
        var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
        points.putAll(before.points());
        points.put(LobbyFunction.ARCHIVE_SLOT, ARCHIVE_SLOTS.stream().sorted(Comparator.comparingDouble(Point::y)
                .thenComparingDouble(Point::z).thenComparingDouble(Point::x)).toList());
        return new LobbyPlan(before.bounds(), triggers, before.models(), points, before.zones(), before.altarLights(), texts, before.seats());
    }

    /** Sets {@code state} where {@code expected} stands now; anything else means the layout moved under this edit. */
    private static void put(ServerLevel level, BlockPos pos, BlockState state, Block expected) {
        var now = level.getBlockState(pos);
        if (!now.is(expected)) throw new IllegalStateException(pos.toShortString() + " 应当是 " + expected + "，实际是 " + now);
        level.setBlock(pos, state, 3);
    }

    /** A click marker right above {@code block} (it is air there), and the trigger the scan makes of it. */
    private static Trigger bind(ServerLevel level, LobbyFunction f, BlockPos block, float yaw) {
        MarkerStands.spawnOn(level, MarkerSpec.simple(f, Binding.CLICK), block, yaw);
        return new Trigger(f, cell(block), MarkerScan.blockId(level.getBlockState(block)), anchor(block, yaw));
    }
    private static Cell cell(BlockPos pos) { return new Cell(pos.getX(), pos.getY(), pos.getZ()); }
    private static Point anchor(BlockPos block, float yaw) { return new Point(block.getX() + .5, block.getY() + 1, block.getZ() + .5, yaw); }

    @GameTest(maxTicks = 200_000)
    public void editsTheBuiltInDefaultLobbyThroughPublishing(GameTestHelper test) {
        var property = System.getProperty(TestProperties.DEFAULT_LOBBY_EDIT);
        if (property == null || property.isBlank()) { test.succeed(); return; }
        var job = new Job(test.getLevel().getServer(), Path.of(property).toAbsolutePath().normalize());
        TestTeardown.atEnd(test, job::close);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(job.tick(), "Default lobby edit: " + job.stage))
                .thenExecute(() -> LOGGER.info("默认大厅包已写出：{}", job.target))
                .thenSucceed();
    }

    private static final class Job {
        enum Stage { IMPORTING, PACKING, DONE }

        private final Path target;
        private final int maxSize = HardRushProperties.lobbyMaxSize();
        private final PreparedPack base;
        private final RuntimeLevelHandle handle;
        private final ChunkWarmup hold;
        private final Box range;
        private final DraftImport importing;
        private PackBuild build;
        private LobbyPlan expected;
        Stage stage = Stage.IMPORTING;

        Job(MinecraftServer server, Path target) {
            this.target = target;
            try {
                base = PreparedPack.read(LobbyInstall.Source.builtIn(), PackLimits.forServer(maxSize), SanitizeMode.DRAFT);
            } catch (IOException | PackException e) {
                throw new IllegalStateException("读不了内置默认大厅包", e);
            }
            handle = LobbyDimension.openTemporary(server);
            handle.setTickWhenEmpty(true);
            var level = handle.asLevel();
            // The range a draft made from this pack gets (Workshop.tickImports), so the build accepts exactly what
            // publishing that draft would.
            var bounds = base.manifest().bounds();
            var center = DraftImport.horizontalCenter(bounds);
            range = Draft.create(base.manifest().id(), base.manifest().name(), "默认大厅", maxSize)
                    .withBorder(center.x(), center.z(), DraftImport.diameterFor(maxSize, bounds, maxSize))
                    .range(level.getMinY(), level.getMinY() + level.getHeight() - 1);
            // A temporary dimension never saves: keep every chunk loaded from the import until the capture.
            hold = new ChunkWarmup(level, range);
            importing = new DraftImport(null, DraftImport.pack(LobbyInstall.Source.builtIn(), maxSize), handle::asLevel);
        }

        /** True once the pack is written. Throws on any failure. */
        boolean tick() {
            switch (stage) {
                case IMPORTING -> {
                    if (!hold.tick() || !importing.tick()) return false;
                    expected = edit(handle.asLevel(), base.plan());
                    build = new PackBuild(handle.asLevel(), range, OptionalInt.empty(), maxSize);
                    stage = Stage.PACKING;
                }
                case PACKING -> {
                    build.tick();
                    switch (build.stage()) {
                        case FAILED -> throw new IllegalStateException("发布验收没有通过：" + build.errors() + (build.limit() == null ? "" : "；" + build.limit()));
                        case CAPTURED -> { write(); stage = Stage.DONE; return true; }
                        default -> { }
                    }
                }
                case DONE -> { return true; }
            }
            return false;
        }

        private void write() {
            var warnings = build.problems().stream().filter(p -> p.severity() == Severity.WARNING).toList();
            if (!warnings.isEmpty()) LOGGER.warn("默认大厅包的发布警告：{}", warnings);
            var captured = build.captured();
            var got = canonical(captured.plan());
            var want = canonical(expected);
            if (!got.equals(want)) throw new IllegalStateException("扫描出的布局与编辑预期不一致：\n预期 " + want + "\n实际 " + got);
            var m = base.manifest();
            PackManifest manifest = captured.manifest(m.id(), m.name(), m.authors(), m.description(), m.version() + 1,
                    Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            try {
                captured.write(target, manifest);
                var back = PreparedPack.read(LobbyInstall.Source.file(target), PackLimits.forServer(maxSize), SanitizeMode.INSTALL);
                if (!canonical(back.plan()).equals(want))
                    throw new IllegalStateException("写出的大厅包读回来布局不同");
            } catch (IOException | PackException e) {
                throw new IllegalStateException("写入默认大厅包失败：" + e.getMessage(), e);
            }
        }

        /**
         * The plan as JSON with every yaw wrapped into [-180, 180): an entity loaded from a tile reports 180° as -180°,
         * which faces the same way.
         */
        private static String canonical(LobbyPlan plan) {
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            plan.points().forEach((f, list) -> points.put(f, list.stream().map(Job::wrap).toList()));
            var wrapped = new LobbyPlan(plan.bounds(),
                    plan.triggers().stream().map(t -> new Trigger(t.function(), t.block(), t.blockId(), wrap(t.anchor()))).toList(),
                    plan.models().stream().map(m -> new Model(m.function(), wrap(m.point()))).toList(), points, plan.zones(), plan.altarLights(),
                    plan.texts().stream().map(t -> new TextSlot(t.function(), t.sign(), wrap(t.anchor()))).toList(), plan.seats());
            return LobbyPlanJson.write(LobbyPlanJson.planToJson(wrapped));
        }
        private static Point wrap(Point p) { return new Point(p.x(), p.y(), p.z(), Mth.wrapDegrees(p.yaw())); }

        void close() {
            importing.cancel();
            if (build != null) build.close();
            hold.close();
            handle.delete();
        }
    }
}
