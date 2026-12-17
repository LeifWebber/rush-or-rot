package dev.rushorrot.gametest;

import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;

/**
 * Test artifact only: the difficulty a creature tagged {@link #TAG} reads as its own tick begins
 * ({@code gametest.mixin.DifficultyProbeMixin}), for tests that must see a tick run through {@code ServerLevel}.
 */
public final class DifficultyProbe {
    public static final String TAG = "ror_gametest.difficulty_probe";
    private static final Map<Entity, Difficulty> READ = new IdentityHashMap<>();

    private DifficultyProbe() {}

    public static void read(Entity entity, Difficulty difficulty) { READ.put(entity, difficulty); }
    /** What {@code entity} last read, and forgets it; null if it has not ticked since. */
    public static Difficulty take(Entity entity) { return READ.remove(entity); }
}
