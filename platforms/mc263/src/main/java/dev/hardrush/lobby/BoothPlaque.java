package dev.hardrush.lobby;

import com.mojang.math.Transformation;
import dev.hardrush.core.lobby.PlaqueLayout;
import dev.hardrush.core.lobby.plan.BoothSpacing;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.world.mixin.DisplayAccessor;
import dev.hardrush.world.mixin.TextDisplayAccessor;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.util.Brightness;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The plaque over a figure on a hunt booth, an archive stand or a podium ({@link PlaqueLayout}): one packet-only text
 * display per viewer, never in the world, in place of the figure's own name tag. Unlike a name tag it wraps to the
 * room beside its stand, hides behind walls and nearer figures instead of showing through them, keeps its brightness
 * in the dark, and shows its details only to a viewer close by. Display entities take no clicks, so the figure under
 * it still does.
 *
 * <p>The lines are laid out on the server, phrase by phrase, as wide as the room beside the stand; the client never
 * breaks them again, so a phrase such as {@code 已守擂 4 轮} or a long name always stays whole.
 *
 * <p>The owner says what the plaque reads ({@link #say}) and where its viewer stands ({@link #approach}); either sends
 * the viewer only what changed. The headline stays where it is either way ({@link PlaqueLayout#lift}).
 */
public final class BoothPlaque {
    /**
     * One line of a plaque as its owner writes it: phrases that each stay whole, joined by {@code separator} where they
     * share a line. The plaque breaks it between phrases where it is wider than the room ({@link PlaqueLayout#pack}).
     */
    public record Line(List<Component> phrases, String separator) {
        /** Between two pieces of information on one line. */
        public static final String DOT = " · ";

        public Line {
            phrases = List.copyOf(phrases); Objects.requireNonNull(separator);
            if (phrases.isEmpty()) throw new IllegalArgumentException("A line has a phrase");
        }
        /** A line of one phrase, never broken. */
        public static Line of(Component phrase) { return new Line(List.of(phrase), ""); }
        /** Pieces of information, joined by {@link #DOT}. */
        public static Line dotted(List<Component> phrases) { return new Line(phrases, DOT); }
        /** The line as it reads unbroken. */
        public String getString() {
            return String.join(separator, phrases.stream().map(Component::getString).toList());
        }
        /** The line laid out at most {@code room} pixels wide, one component a line. */
        List<Component> layout(int room) {
            var out = new ArrayList<Component>();
            int at = 0;
            for (int count : PlaqueLayout.pack(phrases.stream().map(Component::getString).toList(), separator, room)) {
                // A lone phrase is the line itself, its style kept at the top.
                if (count == 1) { out.add(phrases.get(at++)); continue; }
                var line = Component.empty();
                for (int i = 0; i < count; i++) {
                    if (i > 0) line.append(separator);
                    line.append(phrases.get(at + i));
                }
                out.add(line);
                at += count;
            }
            return out;
        }
    }

    /**
     * What a plaque says: its headline, read from afar, and its details, read within {@link PlaqueLayout#NEAR} blocks.
     */
    public record Text(List<Line> headline, List<Line> details) {
        public Text {
            headline = List.copyOf(headline); details = List.copyOf(details);
            if (headline.isEmpty()) throw new IllegalArgumentException("A plaque has a headline");
        }
        /** A plaque whose every line is one phrase. */
        public static Text lines(List<Component> headline, List<Component> details) {
            return new Text(headline.stream().map(Line::of).toList(), details.stream().map(Line::of).toList());
        }
        public static Text of(Component headline, Component... details) { return lines(List.of(headline), List.of(details)); }
        /** The same plaque with {@code more} details after its own. */
        public Text withDetails(List<Line> more) {
            if (more.isEmpty()) return this;
            var all = new ArrayList<>(details); all.addAll(more);
            return new Text(headline, all);
        }
    }

    /** {@code lines} laid out at most {@code room} pixels wide. */
    private static List<Component> layout(List<Line> lines, int room) {
        return lines.stream().flatMap(line -> line.layout(room).stream()).toList();
    }

    private final Display.TextDisplay entity;
    /** Where the plaque's foot rests with no room kept for details: just over the figure's head. */
    private final Vec3 base;
    /** How wide, in font pixels, the lines are laid out: the room beside the stand. */
    private final int room;
    private Text text;
    /** Detail lines kept free under the headline. */
    private int reserve;
    private boolean near;

    /**
     * A plaque {@code base} is the foot of, laid out {@code lineWidth} pixels wide, with {@code reserve} lines kept free
     * for details under its headline; its details show at once to a viewer whose eyes are at {@code eye}.
     */
    BoothPlaque(Level level, Vec3 base, int lineWidth, Text text, int reserve, Vec3 eye) {
        if (reserve < 0) throw new IllegalArgumentException("Negative reserve");
        entity = new Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
        CampMannequins.claim(entity);
        this.base = base;
        entity.setPos(base);
        var display = (DisplayAccessor) entity;
        display.hardrush$setBillboardConstraints(Display.BillboardConstraints.CENTER);
        display.hardrush$setBrightnessOverride(Brightness.FULL_BRIGHT);
        // The lines are laid out here; the client must not break them again.
        ((TextDisplayAccessor) entity).hardrush$setLineWidth(PlaqueLayout.UNWRAPPED);
        room = lineWidth;
        this.text = Objects.requireNonNull(text); this.reserve = reserve;
        near = PlaqueLayout.near(false, eye.distanceTo(base));
        apply();
    }

    /** The plaque over a figure standing on {@code stand}. */
    static BoothPlaque over(Level level, Point stand, int lineWidth, Text text, int reserve, Vec3 eye) {
        return new BoothPlaque(level, LobbyWorld.position(stand).add(0, PlaqueLayout.OVER_HEAD, 0), lineWidth, text, reserve, eye);
    }

    /** The line width of each stand's plaque, in {@code stands}' order: the room beside it on its level. */
    static int[] lineWidths(List<Point> stands) {
        var nearest = BoothSpacing.nearest(stands);
        var out = new int[nearest.length];
        for (int i = 0; i < nearest.length; i++) out[i] = PlaqueLayout.lineWidth(nearest[i]);
        return out;
    }

    int id() { return entity.getId(); }

    Display.TextDisplay entity() { return entity; }

    Text text() { return text; }

    /** Everything a client needs to draw the plaque. */
    void spawn(Consumer<Packet<? super ClientGamePacketListener>> send) { CampMannequins.spawn(entity, send); }

    /** Everything a client needs to draw the plaque as its viewer reads it now; only reads, unlike {@link #spawn}. */
    void pairing(Consumer<? super Packet<? super ClientGamePacketListener>> send) { CampMannequins.pairing(entity, send); }

    /** Says {@code next}, keeping {@code reserve} detail lines free; sends nothing when neither changed. */
    void say(Text next, int reserve, Consumer<Packet<? super ClientGamePacketListener>> send) {
        if (reserve < 0) throw new IllegalArgumentException("Negative reserve");
        if (next.equals(text) && reserve == this.reserve) return;
        text = next; this.reserve = reserve;
        apply();
        flush(send);
    }

    /** The viewer's eyes are at {@code eye}: shows or hides the details as they come near or go away. */
    void approach(Vec3 eye, Consumer<Packet<? super ClientGamePacketListener>> send) {
        boolean next = PlaqueLayout.near(near, eye.distanceTo(base));
        if (next == near) return;
        near = next;
        apply();
        flush(send);
    }

    /** Whether the details show to this plaque's viewer now. */
    boolean near() { return near; }

    private void apply() {
        var headline = layout(text.headline(), room);
        var details = layout(text.details(), room);
        var lines = near ? java.util.stream.Stream.concat(headline.stream(), details.stream()).toList() : headline;
        var shown = Component.empty();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) shown.append("\n");
            shown.append(lines.get(i));
        }
        ((TextDisplayAccessor) entity).hardrush$setText(shown);
        float lift = (float) PlaqueLayout.lift(reserve, details.size(), near);
        ((DisplayAccessor) entity).hardrush$setTransformation(new Transformation(new Vector3f(0, lift, 0),
                new Quaternionf(), new Vector3f(1, 1, 1), new Quaternionf()));
    }

    /** The text and the lift go in one packet, so the headline never jumps between them. */
    private void flush(Consumer<Packet<? super ClientGamePacketListener>> send) {
        var data = entity.getEntityData().packDirty();
        if (data != null) send.accept(new ClientboundSetEntityDataPacket(entity.getId(), data));
    }
}
