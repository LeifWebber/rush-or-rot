package dev.rushorrot.protection;

/** Launch-time protection survives owner movement, disconnect and projectile NBT reload. */
public interface ProtectionOriginHolder {
    boolean ror$protectedOrigin();
    void ror$protectedOrigin(boolean protectedOrigin);
}
