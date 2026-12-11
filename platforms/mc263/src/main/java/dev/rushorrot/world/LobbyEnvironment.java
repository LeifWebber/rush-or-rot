package dev.rushorrot.world;

import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.core.lobby.plan.PackEnvironment.Weather;
import dev.rushorrot.core.lobby.workshop.DraftDayCycle;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Reading and changing a lobby dimension's own environment ({@link LobbyLevel}): what {@code /weather}, {@code /time}
 * and {@code /difficulty} do there and what the toolbox's environment page does, through the same calls; and the
 * environment a pack carries (issue 146), {@link #capture captured} from a draft on publish and {@link #apply applied}
 * to the dimension a pack is installed or imported into. {@code /time} reaches the dimension's clocks through Fantasy
 * (each level's own clock manager); the toolbox calls the same clock methods the command does.
 */
// TODO: [Refactor] A lobby dimension's environment staying its own leans on Fantasy 0.8.4 as much as on vanilla 26.3:
// Fantasy's TimeCommandMixin (every /time method takes the source level's clockManager()), PlayerListMixin
// (sendLevelInfo sends the level's clocks), ServerLevelMixin (weather packets only to the level's players; sleeping
// moves the level's clock), and vanilla's DifficultyCommand query, ServerPlayer.teleport and PlayerList.respawn sending
// the new level's difficulty. After a Minecraft or Fantasy upgrade check each of these, and the time marker ids in
// DraftDayCycle.
public final class LobbyEnvironment {
    private LobbyEnvironment() {}

    // ---- Weather ------------------------------------------------------------------------------------------------

    public static Weather weather(LobbyLevel level) {
        var data = level.getWeatherData();
        return !data.isRaining() ? Weather.CLEAR : data.isThundering() ? Weather.THUNDER : Weather.RAIN;
    }

    /** {@code /weather <weather>} without a duration: the same parameters vanilla samples. */
    public static void setWeather(LobbyLevel level, Weather weather) {
        var random = level.getRandom();
        switch (weather) {
            case CLEAR -> level.setWeatherParameters(ServerLevel.RAIN_DELAY.sample(random), 0, false, false);
            case RAIN -> level.setWeatherParameters(0, ServerLevel.RAIN_DURATION.sample(random), true, false);
            case THUNDER -> level.setWeatherParameters(0, ServerLevel.THUNDER_DURATION.sample(random), true, true);
        }
    }

    // ---- Time ---------------------------------------------------------------------------------------------------

    /** Where the dimension's day is, 0 to 23999. */
    public static int timeOfDay(LobbyLevel level) { return DraftDayCycle.timeOfDay(totalTicks(level)); }

    private static long totalTicks(LobbyLevel level) {
        return level.dayClock().map(clock -> level.clockManager().getInstance(clock).totalTicks()).orElse(0L);
    }

    /** Whether the dimension's day moves on: its {@code advance_time} is on and its clock not paused. */
    public static boolean dayCycleRunning(LobbyLevel level) {
        return level.getGameRules().get(GameRules.ADVANCE_TIME)
                && level.dayClock().map(clock -> !level.clockManager().getInstance(clock).isPaused()).orElse(false);
    }

    /** {@code /time set <marker>}: on to the marker's next occurrence. */
    public static void setTime(LobbyLevel level, DraftDayCycle.Marker marker) {
        var key = ResourceKey.create(ClockTimeMarkers.ROOT_ID, Identifier.withDefaultNamespace(marker.id));
        level.dayClock().ifPresent(clock -> level.clockManager().moveToTimeMarker(clock, key));
    }

    /**
     * Starts or stops the dimension's day: {@code /gamerule advance_time}, and when starting, {@code /time resume} too
     * if the clock was paused.
     */
    public static void setDayCycle(LobbyLevel level, boolean running) {
        if (level.getGameRules().get(GameRules.ADVANCE_TIME) != running)
            level.getGameRules().set(GameRules.ADVANCE_TIME, running, level.getServer());
        if (running) level.dayClock().ifPresent(clock -> {
            if (level.clockManager().getInstance(clock).isPaused()) level.clockManager().setPaused(clock, false);
        });
    }

    // ---- Difficulty ---------------------------------------------------------------------------------------------

    /**
     * {@code /difficulty} in a lobby dimension: this dimension's difficulty only, told to the players in it, where
     * vanilla sets the server's and tells everybody (MinecraftServer.setDifficulty). A hardcore server stays hard, as
     * there.
     */
    public static void setDifficulty(LobbyLevel level, Difficulty difficulty) {
        level.setOwnDifficulty(level.getServer().getWorldData().isHardcore() ? Difficulty.HARD : difficulty);
        level.setSpawnSettings(level.isSpawningMonsters());
        var data = level.getLevelData();
        var packet = new ClientboundChangeDifficultyPacket(data.getDifficulty(), data.isDifficultyLocked());
        for (var player : level.players()) player.connection.send(packet);
    }

    // ---- What a pack carries (issue 146) ------------------------------------------------------------------------

    /**
     * The time and weather a pack published from this dimension carries: where its day stands (and its moon), whether
     * the day moves, the weather now and whether it changes by itself ({@code advance_weather}).
     */
    public static PackEnvironment capture(LobbyLevel level) {
        return PackEnvironment.at(totalTicks(level), dayCycleRunning(level), weather(level), level.getGameRules().get(GameRules.ADVANCE_WEATHER));
    }

    /**
     * Makes the dimension's time and weather the pack's, at once: the clock set and running or not, the weather set
     * and fully there rather than fading in over vanilla's hundred ticks. For a dimension being filled, before its
     * players arrive; the few who may already be there (a builder watching an import) are told.
     */
    public static void apply(LobbyLevel level, PackEnvironment environment) {
        var rules = level.getGameRules();
        level.dayClock().ifPresent(clock -> {
            level.clockManager().setTotalTicks(clock, environment.time());
            if (level.clockManager().getInstance(clock).isPaused()) level.clockManager().setPaused(clock, false);
        });
        if (rules.get(GameRules.ADVANCE_TIME) != environment.dayCycle()) rules.set(GameRules.ADVANCE_TIME, environment.dayCycle(), level.getServer());
        if (rules.get(GameRules.ADVANCE_WEATHER) != environment.weatherCycle())
            rules.set(GameRules.ADVANCE_WEATHER, environment.weatherCycle(), level.getServer());
        boolean wasRaining = level.isRaining();
        setWeather(level, environment.weather());
        level.setRainLevel(environment.weather() == Weather.CLEAR ? 0 : 1);
        level.setThunderLevel(environment.weather() == Weather.THUNDER ? 1 : 0);
        // setRainLevel moves the old level along, so the level's own tick sees no change to broadcast.
        for (var player : level.players()) {
            if (wasRaining != level.isRaining())
                player.connection.send(new ClientboundGameEventPacket(wasRaining ? ClientboundGameEventPacket.STOP_RAINING : ClientboundGameEventPacket.START_RAINING, 0));
            player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE, level.getRainLevel(1)));
            player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE, level.getThunderLevel(1)));
        }
    }
}
