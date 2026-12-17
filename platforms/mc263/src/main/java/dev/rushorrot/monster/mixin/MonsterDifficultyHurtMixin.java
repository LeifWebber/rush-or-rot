package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;

/**
 * The two bodies vanilla asks the difficulty about while they are hurt: a player's damage is scaled by it
 * ({@code Player.hurtServer}), and a zombie calls reinforcements only on hard ({@code Zombie.hurtServer}).
 */
@Mixin({Player.class, Zombie.class})
public abstract class MonsterDifficultyHurtMixin {
    @WrapMethod(method = "hurtServer")
    private boolean hurt(ServerLevel level, DamageSource source, float damage, Operation<Boolean> original) {
        try (var ignored = MonsterDifficulty.hurting((LivingEntity) (Object) this, level, source)) {
            return original.call(level, source, damage);
        }
    }
}
