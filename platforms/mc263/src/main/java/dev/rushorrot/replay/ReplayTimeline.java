package dev.rushorrot.replay;

import dev.rushorrot.round.RoundMoments;
import dev.rushorrot.round.RoundMoments.Moment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Optional;
import net.casual.arcade.replay.io.ReplayFormat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.chunk.ReplayChunkRecorder;
import net.casual.arcade.replay.recorder.chunk.ReplayChunkRecorders;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorders;
import net.casual.arcade.replay.util.flashback.FlashbackMarker;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The round's moments as markers on the timeline of every Flashback recording in progress (issue #156): a coloured point
 * with a line of text at the tick it happened, and where, so an editor sees at a glance who was human or which monster
 * when, and jumps straight to a kill, a revival or the dragon. Everybody's recording gets the same marker, except the
 * player a moment changes: their own recording gets a marker of its own, in its own colour, instead.
 *
 * <p>Flashback keeps one marker per tick; two moments of one tick are joined into one marker ({@link #merged}) where the
 * recording writes them, rather than the later one overwriting the earlier.</p>
 */
public final class ReplayTimeline {
    private static final Logger LOGGER = LoggerFactory.getLogger("Rush or Rot");

    // The markers' colours (RGB), one per kind of moment, each clear on Flashback's dark timeline.
    public static final int ROUND = 0xFFFFFF;
    public static final int DRAGON = 0xAA00FF;
    public static final int FELL = 0xFF5555;
    public static final int SORTIE = 0xFFAA00;
    public static final int REVIVAL = 0x55FFFF;
    public static final int KILL = 0xAA0000;
    public static final int SELF = 0xFFFF55;
    /** Which colour a joined marker takes: the earliest of these among its parts. Any other colour ranks last. */
    private static final int[] PRECEDENCE = {SELF, DRAGON, KILL, FELL, REVIVAL, SORTIE, ROUND};
    /** Between the texts of moments joined into one marker. */
    public static final String JOINER = "｜";

    /** What a marker says, in what colour, and where it happened when that is somewhere in particular. */
    record Mark(String text, int color, Optional<RoundMoments.Spot> spot) {}

    private ReplayTimeline() {}

    /** Listens for the round's moments for the life of the process; called by {@link ReplayCompat#install}. */
    static void install() { RoundMoments.listen(ReplayTimeline::mark); }

    /** Marks {@code moment} on the timeline of every recording that is filming right now. Server thread. */
    static void mark(Moment moment) {
        var everyone = general(moment);
        var changed = moment.transformed().map(RoundMoments.Actor::id).orElse(null);
        for (ReplayPlayerRecorder recorder : ReplayPlayerRecorders.recorders()) {
            boolean own = changed != null && changed.equals(recorder.getRecordingPlayerUUID());
            write(recorder, own ? personal(moment) : everyone);
        }
        // An area recording films no one in particular: it gets what everybody gets.
        for (ReplayChunkRecorder recorder : ReplayChunkRecorders.recorders()) write(recorder, everyone);
    }

    /** The marker everybody's recording gets. */
    static Mark general(Moment moment) {
        return switch (moment) {
            case RoundMoments.RoundStarted ignored -> new Mark("本轮开始", ROUND, moment.spot());
            case RoundMoments.RoundEnded ended -> new Mark("本轮结束 · " + switch (ended.result().kind()) {
                case COMPLETED -> "挑战成功";
                case FAILED -> "挑战失败";
                case ABORTED -> "已中止";
            }, ROUND, moment.spot());
            case RoundMoments.DragonSlain slain -> new Mark(slain.slayer().map(slayer -> slayer.name() + " 屠龙")
                    .orElse("末影龙被击败"), DRAGON, moment.spot());
            case RoundMoments.HumanFell fell -> new Mark(fell.player().name() + " 阵亡 → 化身怪物", FELL, moment.spot());
            case RoundMoments.MonsterDeployed deployed ->
                    new Mark(deployed.player().name() + " 出击（" + deployed.form().label + "）", SORTIE, moment.spot());
            case RoundMoments.MonsterTransformed turned -> new Mark(turned.player().name() + " " + turned.from().label
                    + " → " + turned.to().label, SORTIE, moment.spot());
            case RoundMoments.Revived revived -> new Mark(revived.player().name() + " 复活为人类", REVIVAL, moment.spot());
            case RoundMoments.MonsterKill kill -> new Mark(kill.deathMessage().getString(), KILL, moment.spot());
        };
    }

    /** The marker the recording of the player {@code moment} changes gets instead of the general one. */
    static Mark personal(Moment moment) {
        var text = switch (moment) {
            case RoundMoments.HumanFell ignored -> "【本人】阵亡 → 怪物";
            case RoundMoments.MonsterDeployed deployed -> "【本人】→ 怪物：" + deployed.form().label;
            case RoundMoments.MonsterTransformed turned -> "【本人】→ 怪物：" + turned.to().label;
            case RoundMoments.Revived ignored -> "【本人】→ 人类";
            default -> null;
        };
        return text == null ? general(moment) : new Mark(text, SELF, moment.spot());
    }

    /**
     * Writes {@code mark} into {@code recorder}'s timeline, if it is a Flashback recording filming right now. A paused
     * recording is skipped: its timeline stands still, so the marker would sit on the moment it paused, at a scene that
     * shows nothing of it. Flashback files a marker's place under the recording's current dimension, so a moment in
     * another dimension, or one that happened nowhere in particular, is placed where the recording is filmed from.
     */
    private static void write(ReplayRecorder recorder, Mark mark) {
        try {
            // Only Flashback keeps markers by tick; a ReplayMod recording would need the recording's length, which Arcade
            // offers only through a Kotlin-mangled name.
            if (recorder.getFormat() != ReplayFormat.Flashback || !recorder.isInitialized()
                    || recorder.getPaused() || recorder.getStopped()) return;
            var level = recorder.getLevel();
            Vec3 position = mark.spot().filter(spot -> spot.dimension().equals(level.dimension()))
                    .map(RoundMoments.Spot::position).orElse(null);
            addMarker(recorder, mark.text(), position, mark.color());
        } catch (RuntimeException failure) {
            LOGGER.warn("服务端录像未能写入时间轴标记：{}", mark.text(), failure);
        }
    }

    // TODO: [Refactor] Arcade's addMarker taking a colour and a position has a Kotlin-mangled JVM name (its Duration
    // parameter is a value class) that Java cannot write, and ReplayMarker's public constructor is synthetic, which javac
    // refuses; so the method is called through a handle. Pinned to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY like the
    // mixins; once upstream offers a Java-friendly marker API (GitHub issue #157), call that instead.
    private static final MethodHandle ADD_MARKER = addMarkerHandle();

    private static MethodHandle addMarkerHandle() {
        try {
            return MethodHandles.publicLookup().findVirtual(ReplayRecorder.class, "addMarker-zkXUZaI",
                    MethodType.methodType(void.class, String.class, Vec3.class, Vec2.class, long.class, int.class));
        } catch (ReflectiveOperationException failure) {
            LOGGER.warn("Arcade Replay 的带颜色和位置的标记接口不可用，录像时间轴标记将不带位置", failure);
            return null;
        }
    }

    /**
     * Files a marker in {@code recorder}'s timeline at its current tick. Flashback's writer reads neither the rotation nor
     * the timestamp (a {@code kotlin.time.Duration}, a long on the JVM; 0 is zero), only the name, colour and position.
     */
    private static void addMarker(ReplayRecorder recorder, String text, Vec3 position, int color) {
        // Arcade's position is not nullable: without one, the marker stands where the recording is filmed from.
        if (ADD_MARKER == null || position == null) { recorder.addMarker(text, color); return; }
        try {
            ADD_MARKER.invokeExact(recorder, text, position, Vec2.ZERO, 0L, color);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException(failure);
        }
    }

    /**
     * The one marker a Flashback recording keeps at a tick that already has {@code earlier} when another is written there:
     * both texts, earlier first; the colour that {@linkplain #PRECEDENCE ranks} higher; the earlier place if it has one.
     * Called on the recording's writer thread.
     */
    public static FlashbackMarker merged(FlashbackMarker earlier, String text, int color, FlashbackMarker.Location location) {
        var joined = earlier.getDescription().map(first -> text == null ? first : first + JOINER + text)
                .or(() -> Optional.ofNullable(text));
        int colour = rank(color) < rank(earlier.getColor()) ? color : earlier.getColor();
        return new FlashbackMarker(colour, earlier.getLocation().or(() -> Optional.ofNullable(location)), joined);
    }

    private static int rank(int color) {
        for (int i = 0; i < PRECEDENCE.length; i++) if (PRECEDENCE[i] == color) return i;
        return PRECEDENCE.length;
    }
}
