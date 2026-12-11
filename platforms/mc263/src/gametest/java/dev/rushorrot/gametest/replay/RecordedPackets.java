package dev.rushorrot.gametest.replay;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.minecraft.network.protocol.Packet;

/** The packets watched recorders hand their writers, in order ({@code ReplayWriteCaptureMixin}). */
public final class RecordedPackets {
    private static final Map<ReplayRecorder, List<Packet<?>>> WATCHED = new ConcurrentHashMap<>();

    private RecordedPackets() {}

    /** From now on, everything {@code recorder} writes is appended to the returned list. */
    public static List<Packet<?>> watch(ReplayRecorder recorder) {
        return WATCHED.computeIfAbsent(recorder, ignored -> new CopyOnWriteArrayList<>());
    }

    public static void forget(ReplayRecorder recorder) { WATCHED.remove(recorder); }

    public static void written(ReplayRecorder recorder, Packet<?> packet) {
        var packets = WATCHED.get(recorder);
        if (packets != null) packets.add(packet);
    }
}
