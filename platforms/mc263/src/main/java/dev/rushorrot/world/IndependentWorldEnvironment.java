package dev.rushorrot.world;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.WeatherData;

/**
 * A runtime world with weather of its own (and its own seed for constructor-time structure checks): round worlds, the
 * optional development worlds and lobby dimensions (the camp, workshop drafts). Fantasy keeps each world's weather broadcasts to its own players.
 */
public interface IndependentWorldEnvironment {
    long getSeed();
    WeatherData getWeatherData();

    /** This world's counterpart of {@code MinecraftServer.setWeatherParameters}, which sets the server's weather. */
    default void setWeatherParameters(int clearTime, int weatherTime, boolean raining, boolean thundering) {
        var weather = getWeatherData();
        weather.setClearWeatherTime(clearTime);
        weather.setRainTime(weatherTime);
        weather.setThunderTime(weatherTime);
        weather.setRaining(raining);
        weather.setThundering(thundering);
    }

    /**
     * Whether {@code /weather} run in {@code level} sets the level's own weather rather than the server's: a round's
     * world while its round owns it (or a development world the tooling owns), and any lobby dimension.
     */
    static boolean ownsWeather(ServerLevel level) {
        return level instanceof IndependentWorldEnvironment && (RoundWorldRouting.owns(level) || level instanceof LobbyLevel);
    }
}
