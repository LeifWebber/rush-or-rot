package dev.rushorrot.player.mixin;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.player.ProfileJournal;
import dev.rushorrot.player.ProfileTagged;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class PlayerProfileTagMixin implements ProfileTagged {
    @Unique private ProfileJournal.Generation ror$generation;
    @Unique private boolean ror$isolated;
    @Unique private String ror$suspensionId = "";
    @Unique private CompoundTag ror$loadedProfile;
    @Unique private int ror$lifeSequence;
    @Unique private boolean ror$respawnPermitted;

    @Override public Optional<ProfileJournal.Generation> ror$generation() { return Optional.ofNullable(ror$generation); }
    @Override public void ror$generation(ProfileJournal.Generation generation) { ror$generation = generation; }
    @Override public boolean ror$isolated() { return ror$isolated; }
    @Override public void ror$isolated(boolean isolated) { ror$isolated = isolated; }
    @Override public String ror$suspensionId() { return ror$suspensionId; }
    @Override public void ror$suspensionId(String suspensionId) { ror$suspensionId = suspensionId; }
    @Override public Optional<CompoundTag> ror$loadedProfile() { return Optional.ofNullable(ror$loadedProfile); }
    @Override public void ror$clearLoadedProfile() { ror$loadedProfile = null; }
    @Override public int ror$lifeSequence() { return ror$lifeSequence; }
    @Override public void ror$lifeSequence(int lifeSequence) { ror$lifeSequence = lifeSequence; }
    @Override public boolean ror$respawnPermitted() { return ror$respawnPermitted; }
    @Override public void ror$respawnPermitted(boolean permitted) { ror$respawnPermitted = permitted; }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void ror$loadGeneration(ValueInput input, CallbackInfo ci) {
        ror$generation = null;
        ror$isolated = input.getBooleanOr("ror_isolated", false);
        ror$suspensionId = input.getStringOr("ror_suspension_id", "");
        ror$lifeSequence = Math.max(0, input.getIntOr("ror_life_sequence", 0));
        ror$respawnPermitted = false;
        ror$loadedProfile = RushOrRotProperties.competitionEnabled() && input instanceof PlayerProfileInputAccessor accessor
                ? accessor.ror$input().copy() : null;
        var id = input.getString("ror_round_id");
        long sequence = input.getLongOr("ror_generation", 0);
        if (id.isPresent()) {
            try { ror$generation = new ProfileJournal.Generation(UUID.fromString(id.get()), sequence); }
            catch (IllegalArgumentException invalid) { ror$isolated = true; }
        }
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void ror$saveGeneration(ValueOutput output, CallbackInfo ci) {
        if (ror$generation != null) {
            output.putString("ror_round_id", ror$generation.roundId().toString());
            output.putLong("ror_generation", ror$generation.sequence());
        }
        output.putBoolean("ror_isolated", ror$isolated);
        output.putString("ror_suspension_id", ror$suspensionId);
        output.putInt("ror_life_sequence", ror$lifeSequence);
    }
}
