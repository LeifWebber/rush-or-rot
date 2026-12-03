package dev.hardrush.world;

import dev.hardrush.core.lobby.workshop.DraftDayCycle;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Changing a workshop draft's environment ({@link DraftLevel}): what {@code /weather}, {@code /time} and
 * {@code /difficulty} do there and what the toolbox's environment page does, through the same calls.
 * {@code /time} reaches the draft's clocks through Fantasy (each level's own clock manager); the toolbox calls the
 * same clock methods the command does.
 */
// TODO: [Refactor] A draft's environment staying its own leans on Fantasy 0.8.4 as much as on vanilla 26.3: Fantasy's
// TimeCommandMixin (every /time method takes the source level's clockManager()), PlayerListMixin (sendLevelInfo sends
// the level's clocks), ServerLevelMixin (weather packets only to the level's players; sleeping moves the level's clock),
// and vanilla's DifficultyCommand query, ServerPlayer.teleport and PlayerList.respawn sending the new level's difficulty.
// After a Minecraft or Fantasy upgrade check each of these, and the time marker ids in DraftDayCycle.
public final class DraftEnvironment {
    /** The weather {@code /weather clear|rain|thunder} sets. */
    public enum Weather {
        CLEAR("晴天"), RAIN("下雨"), THUNDER("雷暴");

        public final String label;
        Weather(String label) { this.label = label; }
    }

    private DraftEnvironment() {}

    // ---- Weather ------------------------------------------------------------------------------------------------

    public static Weather weather(DraftLevel level) {
        var data = level.getWeatherData();
        return !data.isRaining() ? Weather.CLEAR : data.isThundering() ? Weather.THUNDER : Weather.RAIN;
    }

    /** {@code /weather <weather>} without a duration: the same parameters vanilla samples. */
    public static void setWeather(DraftLevel level, Weather weather) {
        var random = level.getRandom();
        switch (weather) {
            case CLEAR -> level.setWeatherParameters(ServerLevel.RAIN_DELAY.sample(random), 0, false, false);
            case RAIN -> level.setWeatherParameters(0, ServerLevel.RAIN_DURATION.sample(random), true, false);
            case THUNDER -> level.setWeatherParameters(0, ServerLevel.THUNDER_DURATION.sample(random), true, true);
        }
    }

    // ---- Time ---------------------------------------------------------------------------------------------------

    /** Where the draft's day is, 0 to 23999. */
    public static int timeOfDay(DraftLevel level) {
        return level.dayClock().map(clock -> DraftDayCycle.timeOfDay(level.clockManager().getInstance(clock).totalTicks())).orElse(0);
    }

    /** Whether the draft's day moves on: its {@code advance_time} is on and its clock not paused. */
    public static boolean dayCycleRunning(DraftLevel level) {
        return level.getGameRules().get(GameRules.ADVANCE_TIME)
                && level.dayClock().map(clock -> !level.clockManager().getInstance(clock).isPaused()).orElse(false);
    }

    /** {@code /time set <marker>}: on to the marker's next occurrence. */
    public static void setTime(DraftLevel level, DraftDayCycle.Marker marker) {
        var key = ResourceKey.create(ClockTimeMarkers.ROOT_ID, Identifier.withDefaultNamespace(marker.id));
        level.dayClock().ifPresent(clock -> level.clockManager().moveToTimeMarker(clock, key));
    }

    /**
     * Starts or stops the draft's day: {@code /gamerule advance_time}, and when starting, {@code /time resume} too if the
     * clock was paused.
     */
    public static void setDayCycle(DraftLevel level, boolean running) {
        if (level.getGameRules().get(GameRules.ADVANCE_TIME) != running)
            level.getGameRules().set(GameRules.ADVANCE_TIME, running, level.getServer());
        if (running) level.dayClock().ifPresent(clock -> {
            if (level.clockManager().getInstance(clock).isPaused()) level.clockManager().setPaused(clock, false);
        });
    }

    // ---- Difficulty ---------------------------------------------------------------------------------------------

    /**
     * {@code /difficulty} in a draft: this draft's difficulty only, told to the players in it, where vanilla sets the
     * server's and tells everybody (MinecraftServer.setDifficulty). A hardcore server stays hard, as there.
     */
    public static void setDifficulty(DraftLevel level, Difficulty difficulty) {
        level.setOwnDifficulty(level.getServer().getWorldData().isHardcore() ? Difficulty.HARD : difficulty);
        level.setSpawnSettings(level.isSpawningMonsters());
        var data = level.getLevelData();
        var packet = new ClientboundChangeDifficultyPacket(data.getDifficulty(), data.isDifficultyLocked());
        for (var player : level.players()) player.connection.send(packet);
    }
}
