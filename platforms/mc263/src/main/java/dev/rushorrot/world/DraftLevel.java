package dev.rushorrot.world;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;

/**
 * A workshop draft's dimension (issue 145): a {@link LobbyLevel} its builders may change, with the 2 levels they hold
 * there ({@code permission/DraftCommandScope}) and the toolbox's environment page. Publishing writes its time, weather
 * and biomes into the pack ({@link LobbyEnvironment#capture}); its difficulty and game rules stay with the draft, and so
 * do the structure templates saved in it ({@link DraftTemplates}).
 */
public final class DraftLevel extends LobbyLevel {
    /** Null only while ServerLevel's constructor runs, which takes no template from its level. */
    private final @Nullable DraftTemplates templates;

    DraftLevel(MinecraftServer server, ResourceKey<Level> key, RuntimeLevelConfig config, Style style) {
        super(server, key, config, style);
        templates = new DraftTemplates(server, LobbyDimension.folder(server.getWorldPath(LevelResource.ROOT), key));
    }

    @Override public StructureTemplateManager getStructureTemplateManager() {
        return templates != null ? templates : super.getStructureTemplateManager();
    }
}
