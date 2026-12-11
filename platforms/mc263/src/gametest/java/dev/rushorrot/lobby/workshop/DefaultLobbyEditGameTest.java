package dev.rushorrot.lobby.workshop;

import com.mojang.logging.LogUtils;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.Model;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.Severity;
import dev.rushorrot.core.lobby.plan.TextSlot;
import dev.rushorrot.core.lobby.plan.Trigger;
import dev.rushorrot.gametest.TestProperties;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.lobby.pack.ChunkWarmup;
import dev.rushorrot.lobby.pack.LobbyInstall;
import dev.rushorrot.lobby.pack.LobbyPlanJson;
import dev.rushorrot.lobby.pack.MarkerScan;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.pack.PackBuild;
import dev.rushorrot.lobby.pack.PackException;
import dev.rushorrot.lobby.pack.PackLimits;
import dev.rushorrot.lobby.pack.PreparedPack;
import dev.rushorrot.lobby.pack.SanitizeMode;
import dev.rushorrot.world.LobbyDimension;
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
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import xyz.nucleoid.fantasy.RuntimeLevelHandle;

/**
 * Edits the built-in default lobby ({@code default.rorlobby}) the way the workshop would, without a player: the shipped
 * pack is imported into a throwaway void dimension exactly as a draft made from it ({@link DraftImport#pack}), the
 * {@link #edit} below changes blocks and places marker armor stands in that world, and the same {@link PackBuild}
 * that publishing runs scans, checks and captures the draft's range. Any acceptance error fails the run; so does a
 * scanned plan that differs from what {@link #edit} says it should be, so nothing else drifts. Without errors the pack
 * is written as the next version to the path in {@link TestProperties#DEFAULT_LOBBY_EDIT}, read back as an install
 * would, and is meant to replace {@code platforms/mc263/src/main/resources/rush_or_rot/lobby/default.rorlobby}:
 *
 * <pre>JAVA_TOOL_OPTIONS=-Dror.test.defaultLobbyEdit=$PWD/platforms/mc263/src/main/resources/rush_or_rot/lobby/default.rorlobby \
 *     python3 scripts/gametest.py 'default_lobby_edit_game_test*'</pre>
 *
 * Then name the new version in {@code rush_or_rot/lobby/bundled.txt} ({@code default.rorlobby default-v<N>.rorlobby}).
 * Inert (passes at once) without the property, so the baseline only compiles it. For the next change to the default
 * lobby, replace {@link #edit}; it refuses to run twice over its own result.
 */
public final class DefaultLobbyEditGameTest {
    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * The second and third landing of each kind, beside the one the lobby had (arrivals land exactly on a landing and
     * take them in turn, so three keep players arriving together apart): the central ones two blocks west and east of
     * the plaza's centre, the courtyard's three blocks north and south of its own along the courtyard's west edge, the
     * altar's two blocks west and east at the foot of its south steps. Each faces the way the old one does.
     */
    static final List<Point> ADDED_CENTRAL = List.of(new Point(-1.5, 65, 0.5, 180), new Point(2.5, 65, 0.5, 180));
    static final List<Point> ADDED_MONSTER = List.of(new Point(15.5, 65, -0.5, -90), new Point(15.5, 65, 5.5, -90));
    static final List<Point> ADDED_ALTAR = List.of(new Point(19.5, 65, -10.5, 180), new Point(23.5, 65, -10.5, 180));

    /**
     * The change itself, in the draft's world: returns the plan the scan must then find. Replace this for the next
     * edit of the default lobby.
     */
    static LobbyPlan edit(ServerLevel level, LobbyPlan before) {
        var added = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
        added.put(LobbyFunction.LANDING_CENTRAL, ADDED_CENTRAL);
        added.put(LobbyFunction.LANDING_MONSTER, ADDED_MONSTER);
        added.put(LobbyFunction.LANDING_ALTAR, ADDED_ALTAR);
        var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
        points.putAll(before.points());
        added.forEach((f, more) -> {
            if (before.count(f) != 1) throw new IllegalStateException("默认大厅的【" + f.displayName() + "】已经不是 1 个了：这一步编辑已经做过");
            for (var p : more) {
                // Open floor only: the feet and head blocks are air, the block below is solid.
                var feet = BlockPos.containing(p.x(), p.y(), p.z());
                if (!level.getBlockState(feet).isAir() || !level.getBlockState(feet.above()).isAir() || level.getBlockState(feet.below()).isAir())
                    throw new IllegalStateException(feet.toShortString() + " 站不了人：默认大厅的布局变了");
                MarkerStands.spawn(level, MarkerSpec.simple(f, Binding.POINT), p.x(), p.y(), p.z(), p.yaw());
            }
            var all = new ArrayList<>(before.points(f));
            all.addAll(more);
            // The scan lists points by position (y, z, x).
            all.sort(Comparator.comparingDouble(Point::y).thenComparingDouble(Point::z).thenComparingDouble(Point::x));
            points.put(f, List.copyOf(all));
        });
        return new LobbyPlan(before.bounds(), before.triggers(), before.models(), points, before.zones(), before.altarLights(), before.texts(), before.seats());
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
        private final int maxSize = RushOrRotProperties.lobbyMaxSize();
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
            PackManifest manifest = captured.manifest(m.id(), m.name(), m.credits(), m.version() + 1,
                    Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(), m.look());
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
