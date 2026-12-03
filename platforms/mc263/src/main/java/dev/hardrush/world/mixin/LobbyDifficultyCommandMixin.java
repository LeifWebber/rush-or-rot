package dev.hardrush.world.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import dev.hardrush.world.LobbyEnvironment;
import dev.hardrush.world.LobbyLevel;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.DifficultyCommand;
import net.minecraft.world.Difficulty;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * {@code /difficulty <difficulty>} run in a lobby dimension (the camp, a workshop draft) sets that dimension's own
 * difficulty ({@link LobbyEnvironment}); anywhere else it is vanilla's server-wide setting, which the round's worlds
 * follow. The query form already reads the source's level.
 */
// TODO: [Refactor] Mirrors 26.3's DifficultyCommand.setDifficulty: the "already that difficulty" failure, the success
// message and its return value. After a Minecraft upgrade compare with vanilla again, and check that the query still
// reads source.getLevel().getDifficulty().
@Mixin(DifficultyCommand.class)
public abstract class LobbyDifficultyCommandMixin {
    @Shadow @Final private static DynamicCommandExceptionType ERROR_ALREADY_SAME_DIFFICULTY;

    @WrapMethod(method = "setDifficulty")
    private static int hardrush$draftDifficulty(CommandSourceStack source, Difficulty difficulty, Operation<Integer> original)
            throws CommandSyntaxException {
        if (!(source.getLevel() instanceof LobbyLevel lobby)) return original.call(source, difficulty);
        if (lobby.getDifficulty() == difficulty) throw ERROR_ALREADY_SAME_DIFFICULTY.create(difficulty.getDisplayName());
        LobbyEnvironment.setDifficulty(lobby, difficulty);
        source.sendSuccess(() -> Component.translatable("commands.difficulty.success", difficulty.getDisplayName()), true);
        return 0;
    }
}
