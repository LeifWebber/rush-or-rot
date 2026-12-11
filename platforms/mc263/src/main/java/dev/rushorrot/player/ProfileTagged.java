package dev.rushorrot.player;

import java.util.Optional;
import net.minecraft.nbt.CompoundTag;

/** Generation and quarantine flags persist in vanilla player NBT, without replacing cumulative statistics. */
public interface ProfileTagged {
    Optional<ProfileJournal.Generation> ror$generation();
    void ror$generation(ProfileJournal.Generation generation);
    boolean ror$isolated();
    void ror$isolated(boolean isolated);
    String ror$suspensionId();
    void ror$suspensionId(String suspensionId);
    Optional<CompoundTag> ror$loadedProfile();
    void ror$clearLoadedProfile();
    int ror$lifeSequence();
    void ror$lifeSequence(int lifeSequence);
    boolean ror$respawnPermitted();
    void ror$respawnPermitted(boolean permitted);
}
