package dev.rushorrot.notice;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * A short tune one player alone hears, note by note across server ticks, each where the player stands
 * ({@link ClientEffects#sound}), so it never fades with distance. A note due at tick 0 plays at once; the rest wait in
 * memory for the end of their tick, and a player who left by then misses them. Every tune is played under a {@code
 * key}: {@link #cancel} drops what is left of that key's tunes (a new round), and a stopping server drops everything.
 */
public final class ClientMelody {
    /** One note: {@code tick} after the tune starts, of {@code sound}, at {@code volume} and {@code pitch}. */
    public record Note(int tick, Holder<SoundEvent> sound, float volume, float pitch) {
        public Note {
            Objects.requireNonNull(sound);
            if (tick < 0) throw new IllegalArgumentException("A note cannot play before its tune");
        }
    }

    private record Due(String key, UUID player, Note note, long atTick) {}

    private static final Map<MinecraftServer, List<Due>> PENDING = new IdentityHashMap<>();

    static {
        ServerTickEvents.END_SERVER_TICK.register(ClientMelody::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(PENDING::remove);
    }

    private ClientMelody() {}

    /** Plays {@code notes} to {@code player}, under {@code key}. */
    public static void play(ServerPlayer player, String key, List<Note> notes) {
        Objects.requireNonNull(key);
        var server = player.level().getServer();
        long now = server.getTickCount();
        for (var note : notes) {
            if (note.tick() == 0) sound(player, note);
            else PENDING.computeIfAbsent(server, ignored -> new ArrayList<>())
                    .add(new Due(key, player.getUUID(), note, now + note.tick()));
        }
    }

    /** Drops the notes of {@code key}'s tunes still to play on {@code server}. */
    public static void cancel(MinecraftServer server, String key) {
        var due = PENDING.get(server);
        if (due != null) due.removeIf(d -> d.key().equals(key));
    }

    private static void tick(MinecraftServer server) {
        var due = PENDING.get(server);
        if (due == null || due.isEmpty()) return;
        long now = server.getTickCount();
        var playing = new ArrayList<Due>();
        due.removeIf(d -> d.atTick() <= now && playing.add(d));
        for (var d : playing) {
            var player = server.getPlayerList().getPlayer(d.player());
            if (player != null) sound(player, d.note());
        }
    }

    private static void sound(ServerPlayer player, Note note) {
        if (player.connection == null) return;
        ClientEffects.sound(player, note.sound(), SoundSource.PLAYERS, note.volume(), note.pitch());
    }
}
