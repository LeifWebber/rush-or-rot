package dev.rushorrot.replay;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.VersionParsingException;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Applies the ServerReplay compatibility mixins ({@code rush_or_rot.replay.mixins.json}) only where they were verified: the
 * recorder library inside ServerReplay, Arcade Replay ({@value #ARCADE_REPLAY}), is installed in a version matching
 * {@link #VERIFIED_ARCADE_REPLAY}. Without it nothing of Arcade is ever loaded and the server behaves exactly as without
 * this layer; with any other version the layer stays off with a warning instead of guessing at internals that may have
 * moved. Never refers to an Arcade class itself.
 */
public final class ReplayMixinPlugin implements IMixinConfigPlugin {
    /** The mod id of Arcade Replay, which may come nested in ServerReplay or in another mod. */
    public static final String ARCADE_REPLAY = "arcade-replay";
    /**
     * The Arcade Replay versions the replay mixins were checked against, as a Fabric version predicate (a range is written
     * as {@code ">=a <b"}). Widen it only after checking the mixin targets in the new version, together with the
     * compile-time dependency in platforms/mc263/build.gradle and the ServerReplay in gradle/test-server-mods.lock.json.
     */
    public static final String VERIFIED_ARCADE_REPLAY = "0.14.0-beta.22";

    private static final Logger LOGGER = LoggerFactory.getLogger("Rush or Rot");

    /** Decided once, however many mixin configurations ask. */
    private static final class Decision {
        static final boolean ACTIVE = decide();
    }

    /** Whether the replay compatibility mixins apply in this process. */
    public static boolean active() { return Decision.ACTIVE; }

    private static boolean decide() {
        var container = FabricLoader.getInstance().getModContainer(ARCADE_REPLAY);
        if (container.isEmpty()) return false;
        var version = container.get().getMetadata().getVersion();
        VersionPredicate verified;
        try {
            verified = VersionPredicate.parse(VERIFIED_ARCADE_REPLAY);
        } catch (VersionParsingException failure) {
            throw new IllegalStateException("Invalid verified Arcade Replay range " + VERIFIED_ARCADE_REPLAY, failure);
        }
        if (verified.test(version)) {
            LOGGER.info("服务端录像兼容层已启用（Arcade Replay {}）", version.getFriendlyString());
            return true;
        }
        LOGGER.warn("""
                检测到 Arcade Replay {}（ServerReplay 内置的录像库），Rush or Rot 只验证过 {}：服务端录像兼容层未启用，\
                录像中的怪物伪装等外观可能不正确（跳转时间轴或从中间导出时）。""",
                version.getFriendlyString(), VERIFIED_ARCADE_REPLAY);
        return false;
    }

    @Override public void onLoad(String mixinPackage) {}

    @Override public String getRefMapperConfig() { return null; }

    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return active(); }

    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override public List<String> getMixins() { return null; }

    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
