package dev.rushorrot.gametest.replay;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.casual.arcade.replay.recorder.ReplayRecorder;

/** The profiles watched recorders create their Flashback replay's own player with, in order ({@code FlashbackPlayerCaptureMixin}). */
public final class RecordedLocalPlayers {
    private static final Map<ReplayRecorder, List<GameProfile>> WATCHED = new ConcurrentHashMap<>();

    private RecordedLocalPlayers() {}

    /** From now on, the profile of every {@code create_local_player} {@code recorder} writes is appended to the returned list. */
    public static List<GameProfile> watch(ReplayRecorder recorder) {
        return WATCHED.computeIfAbsent(recorder, ignored -> new CopyOnWriteArrayList<>());
    }

    public static void forget(ReplayRecorder recorder) { WATCHED.remove(recorder); }

    public static void written(ReplayRecorder recorder, GameProfile profile) {
        var profiles = WATCHED.get(recorder);
        if (profiles != null) profiles.add(profile);
    }
}
