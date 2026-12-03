package dev.hardrush.world.mixin;

import dev.hardrush.world.IndependentWorldEnvironment;
import dev.hardrush.world.RoundWorldRouting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.WeatherCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * {@code /weather} sets the weather of the world it runs in when that world has its own ({@link
 * IndependentWorldEnvironment#ownsWeather}: a round's world, the camp, a workshop draft); the console stands in the round.
 */
// TODO: [Refactor] 26.3's WeatherCommand.setClear/setRain/setThunder each call MinecraftServer.setWeatherParameters once
// with the source's duration. After a Minecraft upgrade check that /weather still sets weather only there.
@Mixin(WeatherCommand.class)
public abstract class RoundWeatherCommandMixin {
    @ModifyVariable(method = {"setClear", "setRain", "setThunder"}, at = @At("HEAD"), argsOnly = true)
    private static CommandSourceStack hardrush$consoleWeatherInRound(CommandSourceStack source) {
        return RoundWorldRouting.commandSource(source);
    }

    @Redirect(method = {"setClear", "setRain", "setThunder"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;setWeatherParameters(IIZZ)V"))
    private static void hardrush$weatherInSourceLevel(MinecraftServer server, int clearTime, int weatherTime,
            boolean raining, boolean thundering, CommandSourceStack source, int duration) {
        if (IndependentWorldEnvironment.ownsWeather(source.getLevel()))
            ((IndependentWorldEnvironment) source.getLevel()).setWeatherParameters(clearTime, weatherTime, raining, thundering);
        else server.setWeatherParameters(clearTime, weatherTime, raining, thundering);
    }
}
