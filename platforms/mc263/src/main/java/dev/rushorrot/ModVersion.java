package dev.rushorrot;

/** The version of the installed Rush or Rot mod, as Fabric's loader reports it. */
public final class ModVersion {
    private ModVersion() {}

    /** The friendly version string from the mod's metadata, e.g. {@code 0.1.0-alpha+mc26.3}; {@code "unknown"} outside a Fabric launch. */
    public static String current() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("rush_or_rot")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
    }

    /** {@link #current()} as players read it, without the build metadata: {@code 0.1.0-alpha}. The records keep the whole. */
    public static String release() { return dev.rushorrot.core.record.ModVersions.release(current()); }
}
