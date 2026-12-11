package dev.rushorrot.world.mixin;

import dev.rushorrot.world.IndependentWorldEnvironment;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.WeatherData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ServerLevel.class)
public abstract class RoundWeatherMixin {
    // Fantasy already scopes weather broadcasts to each level; initial weather still uses the server data.
    @Redirect(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;getWeatherData()Lnet/minecraft/world/level/saveddata/WeatherData;"))
    private WeatherData ror$initialWeather(MinecraftServer server) {
        if ((Object) this instanceof IndependentWorldEnvironment level) return level.getWeatherData();
        return server.getWeatherData();
    }
}
