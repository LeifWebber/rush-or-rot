package dev.rushorrot.combat.mixin;

import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.combat.CombatOriginCodec;
import dev.rushorrot.combat.CombatOriginHolder;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Entity.class)
public abstract class CombatEntityMixin implements CombatOriginHolder {
    @Unique private CombatOrigin ror$origin;
    @Unique private boolean ror$sealed;
    @Override public Optional<CombatOrigin> ror$combatOrigin() { return Optional.ofNullable(ror$origin); }
    @Override public boolean ror$combatOriginSealed() { return ror$sealed; }
    @Override public void ror$sealCombatOrigin(Optional<CombatOrigin> origin) {
        if (!ror$sealed) { ror$origin = origin.orElse(null); ror$sealed = true; }
    }
    @Inject(method="saveWithoutId", at=@At("TAIL"))
    private void saveOrigin(ValueOutput output, CallbackInfo ci) {
        if (ror$sealed) output.putString("ror_combat_origin", ror$origin == null ? "" : CombatOriginCodec.encode(ror$origin));
    }
    @Inject(method="load", at=@At("TAIL"))
    private void loadOrigin(ValueInput input, CallbackInfo ci) {
        // Historical entities with no snapshot remain unknown; reassigning owner cannot manufacture provenance.
        ror$origin = CombatOriginCodec.decode(input.getStringOr("ror_combat_origin", "")).orElse(null);
        ror$sealed = ror$origin != null || (Object)this instanceof net.minecraft.world.entity.projectile.Projectile
                || (Object)this instanceof net.minecraft.world.entity.item.PrimedTnt;
    }
}
