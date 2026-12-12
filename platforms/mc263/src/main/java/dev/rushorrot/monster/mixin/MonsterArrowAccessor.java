package dev.rushorrot.monster.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Vanilla 26.3 has {@code AbstractArrow.setBaseDamage} but no getter for the damage the native model rolled. */
@Mixin(AbstractArrow.class)
public interface MonsterArrowAccessor {
    @Accessor("baseDamage") double ror$getBaseDamage();
}
