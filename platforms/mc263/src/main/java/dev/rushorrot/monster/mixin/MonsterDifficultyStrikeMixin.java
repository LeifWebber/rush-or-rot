package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.monster.spider.CaveSpider;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.monster.zombie.Zombie;
import org.spongepowered.asm.mixin.Mixin;

/**
 * The kinds whose blow leaves something behind that vanilla measures by difficulty once the damage is dealt: a burning
 * zombie's fire, a husk's hunger, a cave spider's and a bee's poison. The attacker's own tick already reads for the
 * attacker; this reads for whoever was struck, after {@code hurtServer} has returned.
 */
@Mixin({Zombie.class, Husk.class, CaveSpider.class, Bee.class})
public abstract class MonsterDifficultyStrikeMixin {
    @WrapMethod(method = "doHurtTarget")
    private boolean strike(ServerLevel level, Entity target, Operation<Boolean> original) {
        try (var ignored = MonsterDifficulty.striking(target)) {
            return original.call(level, target);
        }
    }
}
