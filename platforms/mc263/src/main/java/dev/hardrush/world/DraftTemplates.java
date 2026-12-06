package dev.hardrush.world;

import com.mojang.logging.LogUtils;
import dev.hardrush.world.mixin.MinecraftServerStorageAccessor;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.loader.DirectoryTemplateSource;
import net.minecraft.world.level.levelgen.structure.templatesystem.loader.TemplatePathFactory;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * A draft's structure templates: what its structure blocks and {@code /place template|jigsaw} save and load, through
 * {@link DraftLevel#getStructureTemplateManager}. A template saved in a draft belongs to that draft alone. It is kept
 * under the draft dimension's {@code generated/}, laid out like the world's own {@code generated/}, and deleted with
 * the dimension. A name is looked up in the draft first, then among the server's templates (built in, data packs, the
 * world's {@code generated/}), which the draft reads but never writes.
 * <p>The server's templates are shared by every world: what round worlds generate, what {@code place template} puts down
 * anywhere. Were a draft to save into them, a builder could replace a village house in every round to come. Here a draft
 * may even save under a vanilla name; the template then differs only inside that draft.
 */
// TODO: [Refactor] StructureTemplateManager is a class, not an interface, so this layer extends it and overrides every
// public method; the superclass still builds its own sources over the world's generated/, which go unused. After a
// Minecraft upgrade check that no new public method reads or writes the superclass's repository behind our back, and
// that every writer still reaches templates through ServerLevel.getStructureTemplateManager: in 26.3 StructureBlockEntity,
// TestInstanceBlockEntity, PlaceCommand, TestCommand and JigsawPlacement do. Readers that take the server's directly
// (world generation, TemplateFeature, FossilFeature) only miss the draft's own templates, which is right for them.
final class DraftTemplates extends StructureTemplateManager {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Vanilla's name for the world directory templates are saved in, kept for the draft's own copy of it. */
    static final String DIRECTORY = "generated";

    private final StructureTemplateManager server;
    private final Map<Identifier, Optional<StructureTemplate>> own = new ConcurrentHashMap<>();
    private final DirectoryTemplateSource saved;
    private final TemplatePathFactory files;

    /** The templates of the draft whose dimension lives in {@code dimensionFolder}. */
    DraftTemplates(MinecraftServer server, Path dimensionFolder) {
        this(server, dimensionFolder.resolve(DIRECTORY),
                server.registryAccess().lookupOrThrow(Registries.BLOCK).filterFeatures(server.getWorldData().enabledFeatures()));
    }

    private DraftTemplates(MinecraftServer server, Path directory, HolderGetter<Block> blocks) {
        super(server.getResourceManager(), ((MinecraftServerStorageAccessor) server).hardrush$storage(), server.getFixerUpper(), blocks);
        this.server = server.getStructureTemplateManager();
        this.saved = new DirectoryTemplateSource(server.getFixerUpper(), blocks, directory, WORLD_STRUCTURE_LISTER, false);
        this.files = new TemplatePathFactory(directory);
    }

    @Override public Optional<StructureTemplate> get(Identifier id) {
        var mine = own.computeIfAbsent(id, this::load);
        return mine.isPresent() ? mine : server.get(id);
    }

    /**
     * The draft's own template of that name, created empty if the draft has none: the caller fills it from the world
     * (a structure block's save), which must never reach a template the server shares.
     */
    @Override public StructureTemplate getOrCreate(Identifier id) {
        return own.compute(id, (name, mine) -> mine != null && mine.isPresent() ? mine : load(name).or(() -> Optional.of(new StructureTemplate())))
                .orElseThrow();
    }

    @Override public boolean save(Identifier id) {
        var template = own.getOrDefault(id, Optional.empty());
        if (template.isEmpty()) return false;
        var file = files.createAndValidatePathToStructure(id, WORLD_STRUCTURE_LISTER);
        try {
            return save(file, template.get(), false);
        } catch (Exception e) {
            LOGGER.warn("草稿结构 {} 保存到 {} 失败", id, file, e);
            return false;
        }
    }

    @Override public Stream<Identifier> listTemplates() { return Stream.concat(saved.list(), server.listTemplates()).distinct(); }

    /** Drops the draft's copy in memory; one saved to disk is read again next time, as vanilla's does. */
    @Override public void remove(Identifier id) { own.remove(id); }

    /** The server reloads its own templates; the draft's come from its directory alone and keep. */
    @Override public void onResourceManagerReload(ResourceManager resourceManager) {}

    @Override public TemplatePathFactory worldTemplates() { return files; }

    @Override public @Nullable TemplatePathFactory testTemplates() { return server.testTemplates(); }

    private Optional<StructureTemplate> load(Identifier id) {
        try {
            return saved.load(id);
        } catch (Exception e) {
            // An invalid name finds nothing, as in vanilla's own lookup.
            return Optional.empty();
        }
    }
}
