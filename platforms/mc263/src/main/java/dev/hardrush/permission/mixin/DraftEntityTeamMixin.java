package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.hardrush.permission.DraftCommandScope;
import java.util.Optional;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * An entity loaded in a draft ({@code /summon}, {@code /data merge entity}, a chunk loading again) does not join the
 * scoreboard team its {@code Team} tag names: teams are the server's, and the mod's own (role models, camp honours,
 * totem drops) must not gain members a builder chose.
 */
// TODO: [Refactor] 26.3's Entity.load reads "Team" with the only ValueInput.getString call in that method and adds the
// entity to the team in a lambda (lambda$load$1); wrapping the read keeps clear of the lambda's synthetic name. After a
// Minecraft upgrade check that the read is still the one that adds the team, and that nothing else does.
@Mixin(Entity.class)
public abstract class DraftEntityTeamMixin {
    @WrapOperation(method = "load(Lnet/minecraft/world/level/storage/ValueInput;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/storage/ValueInput;getString(Ljava/lang/String;)Ljava/util/Optional;"))
    private Optional<String> hardrush$noTeamsFromDrafts(ValueInput input, String key, Operation<Optional<String>> original) {
        var value = original.call(input, key);
        return value.isPresent() && "Team".equals(key) && DraftCommandScope.refusesTeams((Entity) (Object) this) ? Optional.empty() : value;
    }
}
