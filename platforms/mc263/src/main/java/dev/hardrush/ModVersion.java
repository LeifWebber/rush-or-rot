package dev.hardrush;

/** The version of the installed HardRush mod, as Fabric's loader reports it. */
public final class ModVersion {
    private ModVersion() {}

    /** The friendly version string from the mod's metadata; {@code "unknown"} outside a Fabric launch. */
    public static String current() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("hardrush")
                .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
    }
}
