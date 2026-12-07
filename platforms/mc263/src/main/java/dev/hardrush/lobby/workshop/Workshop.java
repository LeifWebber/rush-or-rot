package dev.hardrush.lobby.workshop;

import dev.hardrush.HardRushProperties;
import dev.hardrush.core.lobby.plan.Credit;
import dev.hardrush.core.lobby.plan.PackCredits;
import dev.hardrush.core.lobby.workshop.DraftCredits;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import dev.hardrush.dialog.DialogClicks;
import dev.hardrush.lobby.ButtonMenu;
import dev.hardrush.lobby.pack.BundledPacks;
import dev.hardrush.lobby.pack.LobbyAdmin;
import dev.hardrush.lobby.pack.LobbyInstall;
import dev.hardrush.lobby.pack.LobbyStorage;
import dev.hardrush.notice.Notices;
import dev.hardrush.notice.StatusBars;
import dev.hardrush.permission.HardRushPermissions;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.player.ProfileLookup;
import dev.hardrush.world.LobbyDimension;
import dev.hardrush.world.LobbyWorld;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import xyz.nucleoid.fantasy.RuntimeLevelHandle;

/**
 * The workshop (design 11): drafts, their dimensions and the builders in them. A builder's body is handled by
 * {@link PlayerProfiles} (11.2); this service decides when builders must go back (11.3), keeps their dimensions open
 * while someone builds or an import runs, and owns the draft files. Server thread only; file IO on its own thread.
 */
public final class Workshop {
    private static final Logger LOGGER = LoggerFactory.getLogger("hardrush-workshop");
    private static final Map<MinecraftServer, Workshop> SERVICES = new IdentityHashMap<>();
    public static final int MAX_DRAFTS = 8;
    /** A dimension nobody builds in is saved at once and unloaded after this many ticks. */
    static final int IDLE_UNLOAD_TICKS = 100;
    /** How far below the dimension's bottom a builder falls before being put back at the entry. */
    public static final int VOID_MARGIN = 16;
    /** Where builders arrive in a draft without a central landing marker or an import's guess. */
    public static final Vec3 DEFAULT_ENTRY = new Vec3(0.5, 65, 0.5);
    /** The smallest build range the toolbox shrinks to. */
    public static final int MIN_DIAMETER = 16;
    /** Why a greyed button or a refused action is not for this player. */
    static final String NEEDS_BUILDER = "需要建设者权限", NEEDS_ADMIN = "需要工坊管理员权限";

    /**
     * How a new draft starts (design 11.1, 19). A draft from a pack it may continue (any pack the mod does not ship)
     * is either a revision of it ({@code newLobby} false: its next version, crediting its authors first) or a new
     * lobby built on it ({@code newLobby} true: a new id from v1); the draft page can still switch.
     */
    public sealed interface Seed {
        record CurrentLobby(boolean newLobby) implements Seed {}
        record Blank() implements Seed {}
        /** A {@code .hrlobby} in the pack library, by file name. */
        record Pack(String fileName, boolean newLobby) implements Seed {}
        /** An entry of {@code hardrush/workshop/import}, by name: a save or a building file (workshop administrators). */
        record Import(String name) implements Seed {}
    }

    private static final class Open {
        final RuntimeLevelHandle handle;
        int idle;
        boolean closing;
        Open(RuntimeLevelHandle handle) { this.handle = handle; }
    }

    private final MinecraftServer server;
    private final PlayerProfiles profiles;
    private final WorkshopStorage storage;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "hardrush-workshop");
        thread.setDaemon(true);
        return thread;
    });
    private CompletableFuture<WorkshopStorage.Listing> loading;
    private String failure;
    private final Map<String, Draft> drafts = new TreeMap<>();
    private final Map<String, Open> open = new HashMap<>();
    private final Map<String, DraftImport> imports = new HashMap<>();
    /** Who started each import, told when it is ready. */
    private final Map<String, UUID> importers = new HashMap<>();
    /** Ids never handed out again this session: deleted drafts (Fantasy may still be removing their dimension) and unreadable ones. */
    private final Set<String> retired = new HashSet<>();
    final ButtonMenu.Throttle throttle = new ButtonMenu.Throttle();
    private final ImportFolder importFolder;
    private final WorkshopChecks checks = new WorkshopChecks();
    private final MarkerView view = new MarkerView();
    private final MarkerPreview markerPreview = new MarkerPreview();
    private final Map<String, PublishJob> publishes = new HashMap<>();
    /** Building files being pasted into a draft, and who asked. */
    private final Map<String, DraftImport> pastes = new HashMap<>();
    private final Map<String, UUID> pasters = new HashMap<>();
    /** Builders without their toolbox or checklist, and for how many ticks. */
    private final Map<Toolkit.Missing, Integer> missingTools = new HashMap<>();
    /** What each workshop administrator's publish book showed when they last opened it ({@link #openedPublishBook}). */
    private final Map<UUID, BookOpening> bookOpenings = new HashMap<>();

    private Workshop(MinecraftServer server, PlayerProfiles profiles) {
        this.server = server;
        this.profiles = profiles;
        var root = server.getWorldPath(LevelResource.ROOT);
        storage = new WorkshopStorage(root);
        importFolder = new ImportFolder(root);
        var loaded = new HashSet<String>();
        for (var level : server.getAllLevels())
            if (level.dimension().identifier().getNamespace().equals(LobbyDimension.NAMESPACE)) loaded.add(level.dimension().identifier().getPath());
        loading = CompletableFuture.supplyAsync(() -> {
            try {
                var listing = storage.list();
                var keep = new HashSet<>(listing.directories());
                var drafts = new TreeMap<>(listing.drafts());
                // An import cut short by a stop or crash left a partial world: start over rather than offer it.
                for (var draft : listing.drafts().values()) {
                    if (draft.state() != Draft.State.IMPORTING || loaded.contains(LobbyDimension.WORKSHOP_PREFIX + draft.id())) continue;
                    LOGGER.warn("草稿 {} 的导入没有完成，删除", draft.id());
                    storage.delete(draft.id());
                    keep.remove(draft.id());
                    drafts.remove(draft.id());
                }
                storage.cleanup(keep, loaded);
                return new WorkshopStorage.Listing(drafts, keep);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }, io);
    }

    public static void configure(MinecraftServer server, PlayerProfiles profiles) {
        if (!server.isSameThread()) throw new IllegalStateException("Workshop starts on the server thread");
        SERVICES.put(server, new Workshop(server, profiles));
    }
    public static Optional<Workshop> get(MinecraftServer server) { return Optional.ofNullable(SERVICES.get(server)); }

    /**
     * {@code /hardrush lobby} for builders: the workshop menu, in the lobby or inside a draft. Players reach the
     * same menu through the camp's {@link WorkshopTable}; the command stays for consoles and scripts.
     */
    public static void registerCommands() {
        net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(Commands.literal("hardrush").then(Commands.literal("lobby")
                        .requires(HardRushPermissions.requireWorkshopBuilder())
                        .executes(context -> {
                            var player = context.getSource().getPlayerOrException();
                            var workshop = SERVICES.get(context.getSource().getServer());
                            if (workshop == null) {
                                context.getSource().sendFailure(net.minecraft.network.chat.Component.literal("工坊只在比赛模式下开放。"));
                                return 0;
                            }
                            return workshop.openMenu(player) ? 1 : 0;
                        }))));
        // Breaking a bound block takes the markers bound to it along (design 4.4 item 5).
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, blockEntity) -> {
            if (level instanceof ServerLevel serverLevel && LobbyDimension.isWorkshop(serverLevel)) Toolkit.blockBroken(serverLevel, pos);
        });
    }

    // ---- Queries -------------------------------------------------------------------------------------------------

    /** Drafts by id; empty until the startup listing is read. */
    public Collection<Draft> drafts() { return List.copyOf(drafts.values()); }
    public Optional<Draft> draft(String id) { return Optional.ofNullable(drafts.get(id)); }
    public boolean loaded() { return loading == null && failure == null; }
    public Optional<String> failure() { return Optional.ofNullable(failure); }
    /** What the draft's import is doing, while it runs. */
    public Optional<String> importProgress(String id) { return Optional.ofNullable(imports.get(id)).map(DraftImport::progress); }
    /** Online builders inside {@code id}. */
    public List<ServerPlayer> builders(String id) {
        var key = LobbyDimension.workshopKey(id);
        return server.getPlayerList().getPlayers().stream().filter(p -> profiles.buildingLevel(p).filter(key::equals).isPresent()).toList();
    }
    /** The draft a builder is assigned to. */
    public Optional<Draft> buildingIn(ServerPlayer player) {
        return profiles.buildingLevel(player).flatMap(key -> draftId(key)).map(drafts::get);
    }
    /** Where builders arrive in a draft: its first central landing marker, else what the import suggested. */
    public Vec3 entryPoint(Draft draft) {
        var at = draft.entry();
        return at == null ? DEFAULT_ENTRY : new Vec3(at.x(), at.y(), at.z());
    }
    MinecraftServer server() { return server; }
    WorkshopChecks checks() { return checks; }
    /** What {@code hardrush/workshop/import} holds right now. */
    List<ImportFolder.Entry> importEntries() { return importFolder.list(); }
    /** The library's {@code .hrlobby} files, by name. */
    List<String> libraryPacks() {
        var packs = LobbyStorage.forWorld(server.getWorldPath(LevelResource.ROOT)).packs();
        if (!java.nio.file.Files.isDirectory(packs, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (var list = java.nio.file.Files.list(packs)) {
            return list.filter(p -> java.nio.file.Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS))
                    .map(p -> p.getFileName().toString()).filter(n -> n.endsWith(dev.hardrush.core.lobby.plan.PackManifest.EXTENSION)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }
    Optional<PublishJob> publishJob(String id) { return Optional.ofNullable(publishes.get(id)); }
    Optional<String> pasteProgress(String id) { return Optional.ofNullable(pastes.get(id)).map(DraftImport::progress); }

    /** Test seam: runs the light check of {@code id} now. */
    public Optional<List<dev.hardrush.core.lobby.plan.Problem>> checkNow(String id) {
        var draft = drafts.get(id);
        var level = draft == null ? null : level(id).orElse(null);
        return level == null ? Optional.empty() : Optional.of(checks.check(this, draft, level).problems());
    }
    /** Test seam: the stage of the draft's publish job and the pack it wrote, if any. */
    public Optional<String> publishState(String id) {
        return Optional.ofNullable(publishes.get(id)).map(job -> job.stage().name() + (job.written() == null ? "" : " " + job.written())
                + (job.errors().isEmpty() ? "" : " " + job.errors()));
    }
    /** Test seam: the pack file the draft's publish job wrote, once it has. */
    public Optional<java.nio.file.Path> publishedFile(String id) { return Optional.ofNullable(publishes.get(id)).map(PublishJob::written); }
    /** The file the draft's next publish writes; empty when it makes up a new id from the name (see {@link PublishJob#nextFileName}). */
    public Optional<String> nextPublishFile(String id) { return Optional.ofNullable(drafts.get(id)).map(d -> PublishJob.nextFileName(d, packs())); }
    private java.nio.file.Path packs() { return LobbyStorage.forWorld(server.getWorldPath(LevelResource.ROOT)).packs(); }
    /** The draft's dimension while it is loaded. */
    public Optional<ServerLevel> level(String id) {
        var o = open.get(id);
        return o == null || o.closing ? Optional.empty() : Optional.of(o.handle.asLevel());
    }

    public static Optional<String> draftId(ResourceKey<Level> key) {
        if (!key.identifier().getNamespace().equals(LobbyDimension.NAMESPACE)) return Optional.empty();
        return LobbyDimension.workshopDraft(key.identifier().getPath());
    }

    /**
     * Why a builder must go back to the lobby now (design 11.3), or empty. Checked every tick by {@link #tick} (which
     * tells the builder) and again by the profile service before it touches the body.
     */
    public static Optional<String> leaveReason(ServerPlayer player) {
        var server = player.level().getServer();
        // A checkpoint's own barrier is over within the tick it starts in and never seen here; this is an online
        // recovery, which reloads every body from the checkpoint.
        if (dev.hardrush.storage.FullCheckpointRuntime.saving(server)) return Optional.of("正在恢复比赛进度");
        if (!HardRushPermissions.isWorkshopBuilder(player)) return Optional.of("你已没有建造权限");
        var refusal = dev.hardrush.round.RoundRuntime.buildingRefusal(player);
        if (refusal.isPresent()) return refusal;
        var workshop = SERVICES.get(server);
        if (workshop == null) return Optional.of("工坊已关闭");
        var id = PlayerProfiles.of(server).flatMap(p -> p.buildingLevel(player)).flatMap(Workshop::draftId);
        if (workshop.loaded() && (id.isEmpty() || !workshop.drafts.containsKey(id.get()))) return Optional.of("草稿已被删除");
        return Optional.empty();
    }

    // ---- Actions -------------------------------------------------------------------------------------------------

    public boolean openMenu(ServerPlayer player) {
        // The first look at an empty workshop starts the default draft from the lobby everybody knows (design 11.1),
        // as its next version: usually the mod's own camp, which always starts a lobby of its own.
        if (loaded() && drafts.isEmpty() && HardRushPermissions.isWorkshopBuilder(player)) create(player, new Seed.CurrentLobby(false));
        return WorkshopMenu.open(this, player);
    }

    /** Starts a new draft; returns why it cannot. */
    public Optional<String> create(ServerPlayer actor, Seed seed) {
        if (!HardRushPermissions.isWorkshopBuilder(actor)) return Optional.of(NEEDS_BUILDER);
        if (!loaded()) return Optional.of(failure != null ? "工坊读取出错，请查看日志" : "工坊正在读取，稍等片刻");
        if (drafts.size() >= MAX_DRAFTS) return Optional.of("草稿已满 " + MAX_DRAFTS + " 个，先删除一个");
        var id = nextId();
        String name, source;
        DraftImport.Loader loader;
        // The pack the draft continues; a library pack's is read with it, in tickImports.
        String packId = null;
        int packVersion = 0;
        PackCredits packCredits = PackCredits.EMPTY;
        boolean newLobby = false;
        switch (seed) {
            case Seed.CurrentLobby current -> {
                var lobby = LobbyWorld.open(server);
                var installed = lobby.installation().orElse(null);
                if (installed == null) return Optional.of("大厅还没准备好");
                var copy = LobbyStorage.forWorld(server.getWorldPath(LevelResource.ROOT)).installed(installed.seq());
                name = installed.pack().name();
                source = "当前大厅 " + installed.pack().name() + " v" + installed.pack().version();
                if (!BundledPacks.ships(installed.pack().id())) {
                    packId = installed.pack().id();
                    packVersion = installed.pack().version();
                    packCredits = installed.pack().credits();
                    newLobby = current.newLobby();
                }
                loader = DraftImport.pack(LobbyInstall.Source.file(copy), HardRushProperties.lobbyMaxSize());
            }
            case Seed.Blank ignored -> {
                name = "空白草稿";
                source = "空白";
                loader = DraftImport.blank();
            }
            case Seed.Pack pack -> {
                // Names come back from menu buttons: only an exact library entry is accepted.
                if (!libraryPacks().contains(pack.fileName())) return Optional.of("包库里没有 " + pack.fileName());
                var file = LobbyStorage.forWorld(server.getWorldPath(LevelResource.ROOT)).packs().resolve(pack.fileName());
                // The pack's own name, as the library read it; the file name only while the library has not read it yet.
                name = dev.hardrush.lobby.pack.LobbyAdmin.library(server).packs().stream().filter(p -> p.fileName().equals(pack.fileName()))
                        .filter(p -> p.installable()).findFirst().flatMap(p -> p.manifest()).map(m -> m.name())
                        .orElse(displayName(pack.fileName().substring(0, pack.fileName().length() - dev.hardrush.core.lobby.plan.PackManifest.EXTENSION.length())));
                source = "包库 " + pack.fileName();
                newLobby = pack.newLobby();
                loader = DraftImport.pack(LobbyInstall.Source.file(file), HardRushProperties.lobbyMaxSize());
            }
            case Seed.Import imported -> {
                // Reading arbitrary files the owner put on disk is for workshop administrators (design 19).
                if (!HardRushPermissions.isWorkshopAdmin(actor)) return Optional.of("从存档或建筑文件新建" + NEEDS_ADMIN);
                var entry = importFolder.find(imported.name()).orElse(null);
                if (entry == null) return Optional.of("import 目录里没有 " + imported.name());
                name = displayName(entry.name());
                boolean save = entry.kind() == ImportFolder.Kind.SAVE;
                source = (save ? "存档 " : "建筑文件 ") + entry.name();
                loader = save ? DraftImport.save(entry.path(), storage.dimension(id))
                        : DraftImport.structure(entry.path(), HardRushProperties.lobbyMaxSize(), DraftImport::centredOnOrigin);
            }
        }
        var draft = Draft.create(id, name, source, HardRushProperties.lobbyMaxSize());
        // A library pack is only known once read: until then the draft carries the choice alone (tickImports).
        draft = packId != null ? continuing(draft, packId, packVersion, packCredits, newLobby) : draft.withNewLobby(newLobby);
        drafts.put(id, draft);
        importers.put(id, actor.getUUID());
        persist(draft);
        imports.put(id, new DraftImport(storage.dimension(id), loader, () -> openLevel(drafts.get(id))));
        LOGGER.info("{} 新建草稿 {}（{}）", actor.getScoreboardName(), id, source);
        return Optional.empty();
    }

    /** Enters {@code player} into the draft as a builder (design 11.2); returns why it cannot. */
    public Optional<String> enter(ServerPlayer player, String id) {
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        if (draft.state() != Draft.State.READY) return Optional.of("草稿还在导入，稍等片刻");
        if (!HardRushPermissions.isWorkshopBuilder(player)) return Optional.of(NEEDS_BUILDER);
        if (profiles.buildingLevel(player).isPresent()) return Optional.of("你已经在工坊里了，先离开当前草稿");
        var refusal = dev.hardrush.round.RoundRuntime.enteringWorkshopRefusal(player);
        if (refusal.isPresent()) return refusal;
        // Only on the way in: nothing started in camp can still be pending for somebody who is already in a draft.
        var busy = dev.hardrush.lobby.LobbyRuntime.leavingCampRefusal(player);
        if (busy.isPresent()) return busy;
        if (dev.hardrush.storage.FullCheckpointRuntime.saving(server)) return Optional.of("正在保存比赛进度，稍后再试");
        if (!LobbyWorld.open(server).ready() || !PlayerProfiles.verifiedLobbyBody(player)) return Optional.of("回到营地站稳后再进入工坊");
        var level = openLevel(draft);
        if (level == null) return Optional.of("草稿正在保存，稍后再试");
        if (!profiles.startBuilding(player, level, entryPoint(draft))) return Optional.of("现在不能进入工坊");
        Toolkit.give(player, checks.book(this, id, player, HotbarBooks.Book.CHECKLIST), checks.book(this, id, player, HotbarBooks.Book.PUBLISH));
        var updated = draft.withParticipant(player.getUUID(), player.getScoreboardName(), dev.hardrush.record.PlayerSkins.of(player));
        if (updated != draft) { drafts.put(id, updated); persist(updated); }
        LOGGER.info("{} 进入草稿 {}", player.getScoreboardName(), id);
        return Optional.empty();
    }

    /** Sends a builder back to the lobby; {@code reason} is told to them when not null. */
    public void leave(ServerPlayer player, String reason) {
        missingTools.keySet().removeIf(key -> key.player().equals(player.getUUID()));
        bookOpenings.remove(player.getUUID());
        if (!profiles.stopBuilding(player)) return;
        if (reason != null) Notices.personal(player, reason);
    }

    /** Deletes a draft (workshop administrators); its builders go back first. Returns why it cannot. */
    public Optional<String> delete(ServerPlayer actor, String id) {
        if (!HardRushPermissions.isWorkshopAdmin(actor)) return Optional.of(NEEDS_ADMIN);
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        for (var builder : builders(id)) leave(builder, "草稿 " + Notices.key(draft.name()) + " 已被删除 · 已回到营地");
        discard(id);
        LOGGER.info("{} 删除草稿 {}", actor.getScoreboardName(), id);
        return Optional.empty();
    }

    /**
     * Renames a draft (builders); its next publish carries the new name as the pack name. A blank name keeps
     * the old one. Returns why it cannot.
     */
    public Optional<String> rename(ServerPlayer actor, String id, String name) {
        if (!HardRushPermissions.isWorkshopBuilder(actor)) return Optional.of(NEEDS_BUILDER);
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        var stripped = name.strip();
        if (stripped.isEmpty() || stripped.equals(draft.name())) return Optional.empty();
        Draft updated;
        try { updated = draft.withName(stripped); }
        catch (IllegalArgumentException invalid) { return Optional.of(invalid.getMessage()); }
        drafts.put(id, updated);
        persist(updated);
        LOGGER.info("{} 把草稿 {} 从「{}」改名为「{}」", actor.getScoreboardName(), id, draft.name(), stripped);
        return Optional.empty();
    }

    /** Makes the type of {@code item} the icon the draft publishes with; the stack itself is only looked at. */
    public Optional<String> setIcon(ServerPlayer actor, String id, net.minecraft.world.item.ItemStack item) {
        if (item.isEmpty()) return Optional.empty();
        var icon = dev.hardrush.lobby.pack.PackIcons.id(item);
        return changeLook(actor, id, look -> look.withIcon(icon), "图标改为 " + icon);
    }

    /** Turns the shimmer of the draft's icon on or off. */
    public Optional<String> toggleGlint(ServerPlayer actor, String id) {
        return changeLook(actor, id, look -> look.withGlint(!look.glint()), "切换图标光效");
    }

    private Optional<String> changeLook(ServerPlayer actor, String id, java.util.function.UnaryOperator<dev.hardrush.core.lobby.plan.PackLook> change, String what) {
        if (!HardRushPermissions.isWorkshopBuilder(actor)) return Optional.of(NEEDS_BUILDER);
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        var look = change.apply(draft.look());
        if (look.equals(draft.look())) return Optional.empty();
        Draft updated;
        try { updated = draft.withLook(look); }
        catch (IllegalArgumentException invalid) { return Optional.of(invalid.getMessage()); }
        drafts.put(id, updated);
        persist(updated);
        LOGGER.info("{} 给草稿 {} {}", actor.getScoreboardName(), id, what);
        return Optional.empty();
    }

    // ---- Toolbox actions (design 11.1, 19.1) ---------------------------------------------------------------------

    /** Moves the build range's centre to the builder. */
    public Optional<String> setCenter(ServerPlayer player) {
        return changeDraft(player, d -> d.withBorder(player.getBlockX(), player.getBlockZ(), d.borderDiameter()));
    }

    /** Grows or shrinks the build range by {@code delta} blocks of diameter. */
    public Optional<String> resize(ServerPlayer player, int delta) {
        int max = HardRushProperties.lobbyMaxSize();
        return changeDraft(player, d -> {
            int size = Math.max(MIN_DIAMETER, Math.min(max, d.borderDiameter() + delta));
            return size == d.borderDiameter() ? null : d.withBorder(d.borderCenterX(), d.borderCenterZ(), size);
        });
    }

    /** Leaves the blocks below {@code y} out of publishing ({@code y} itself is kept); null publishes every height again. */
    public Optional<String> setBottom(ServerPlayer player, Integer y) { return changeDraft(player, d -> d.withBottomY(y)); }

    /**
     * The lowest layer "bottom height at my feet" keeps: the block the builder stands on (a slab or carpet counts as
     * that block), not the feet block above it, so the floor itself is published.
     */
    public static int bottomUnderfoot(ServerPlayer player) { return player.getOnPos().getY(); }

    private Optional<String> changeDraft(ServerPlayer player, java.util.function.UnaryOperator<Draft> change) {
        var draft = buildingIn(player).orElse(null);
        if (draft == null || !PlayerProfiles.building(player)) return Optional.of("只能在工坊里调整");
        var updated = change.apply(draft);
        if (updated == null) return Optional.of(draft.borderDiameter() <= MIN_DIAMETER ? "范围已经最小" : "范围已经最大");
        drafts.put(draft.id(), updated);
        persist(updated);
        level(draft.id()).ifPresent(level -> {
            level.getWorldBorder().setCenter(updated.borderCenterX(), updated.borderCenterZ());
            level.getWorldBorder().setSize(updated.borderDiameter());
        });
        return Optional.empty();
    }

    /**
     * Removes every loaded non-player entity inside the build range but the decorations (design 19.1): saves bring
     * their animals and mobs, and dropped items and the like. Mobs go too, though a pack carries them: the button is for
     * clearing them. What {@link #keptByClearMobs} names stays. Returns how many went.
     */
    public Optional<String> clearMobs(ServerPlayer player, java.util.function.IntConsumer removedCount) {
        var draft = buildingIn(player).orElse(null);
        if (draft == null || !PlayerProfiles.building(player)) return Optional.of("只能在工坊里清除生物");
        if (publishing(draft.id())) return Optional.of(PUBLISHING);
        var level = (ServerLevel) player.level();
        int removed = 0;
        for (var entity : toList(level.getAllEntities())) {
            if (entity instanceof net.minecraft.world.entity.player.Player || entity.isRemoved() || keptByClearMobs(entity)) continue;
            if (!level.getWorldBorder().isWithinBounds(entity.blockPosition())) continue;
            entity.discard();
            removed++;
        }
        removedCount.accept(removed);
        return Optional.empty();
    }
    /**
     * What a draft keeps when its mobs are cleared: the decorations a pack carries ({@code TileSanitizer.DECORATIONS}),
     * and leash knots besides (issue #168). A pack holds no knot, since vanilla never saves one ({@code EntityTypes.LEASH_KNOT}
     * is noSave), and installing ties a boat to its fence again from the boat's own {@code leash}. A draft's knot is
     * alive though: with it gone, the boat's next {@code Leashable.tickLeash} finds its holder removed and drops the
     * leash, a lead item and all, and the boat is no longer tied when the draft is published.
     */
    private static boolean keptByClearMobs(net.minecraft.world.entity.Entity entity) {
        return entity.getType() == net.minecraft.world.entity.EntityTypes.LEASH_KNOT
                || dev.hardrush.lobby.pack.TileSanitizer.DECORATIONS.contains(
                        net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
    }
    private static List<net.minecraft.world.entity.Entity> toList(Iterable<net.minecraft.world.entity.Entity> entities) {
        var out = new ArrayList<net.minecraft.world.entity.Entity>();
        entities.forEach(out::add);
        return out;
    }

    /**
     * Pastes a building file from the import folder into the builder's draft (design 19.2): centred horizontally on
     * them, bottom face at their feet, air never overwriting anything. Builders; no undo, the menu asks first.
     */
    public Optional<String> paste(ServerPlayer player, String name) {
        var draft = buildingIn(player).orElse(null);
        if (draft == null || !PlayerProfiles.building(player)) return Optional.of("只能在工坊里贴入");
        if (!HardRushPermissions.isWorkshopBuilder(player)) return Optional.of(NEEDS_BUILDER);
        if (pastes.containsKey(draft.id())) return Optional.of("这个草稿正在贴入另一个建筑");
        if (publishing(draft.id())) return Optional.of(PUBLISHING);
        var entry = importFolder.find(name).filter(e -> e.kind() == ImportFolder.Kind.STRUCTURE).orElse(null);
        if (entry == null) return Optional.of("import 目录里没有建筑文件 " + name);
        var level = (ServerLevel) player.level();
        int x = player.getBlockX(), y = player.getBlockY(), z = player.getBlockZ();
        var loader = DraftImport.pasted(entry.path(), HardRushProperties.lobbyMaxSize(),
                s -> new dev.hardrush.core.lobby.plan.Cell(x - s.sizeX() / 2, y, z - s.sizeZ() / 2));
        pastes.put(draft.id(), new DraftImport(null, loader, () -> level(draft.id()).orElse(null)));
        pasters.put(draft.id(), player.getUUID());
        LOGGER.info("{} 往草稿 {} 贴入 {}（{} {} {}）", player.getScoreboardName(), draft.id(), name, x, y, z);
        return Optional.empty();
    }

    // ---- Publishing (design 11.5) --------------------------------------------------------------------------------

    private static final String PUBLISHING = "草稿正在发布，等发布完成再操作";

    /**
     * A publish job of {@code id} has not finished. It scans and then captures tile by tile, so the mod's own bulk
     * world edits (pasting, clearing mobs) must wait: they would leave half a building in the pack or move what the
     * scan accepted. A builder's hand edits cannot be held back and are their own business.
     */
    private boolean publishing(String id) {
        var job = publishes.get(id);
        return job != null && !job.finished();
    }

    /**
     * Starts publishing a draft as it is now (workshop administrators); returns why it cannot. The job stays, finished
     * or failed, until the next publish of the draft or its deletion: the draft page shows the last outcome.
     */
    public Optional<String> publish(ServerPlayer actor, String id) { return publish(actor, id, null); }

    /**
     * Starts publishing a draft under {@code newName} (null or blank keeps its name), as {@link #publish(ServerPlayer, String)}.
     * The draft is renamed only once nothing refuses the publish: a refused publish changes nothing.
     */
    public Optional<String> publish(ServerPlayer actor, String id, String newName) {
        if (!HardRushPermissions.isWorkshopAdmin(actor)) return Optional.of(NEEDS_ADMIN);
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        if (draft.state() != Draft.State.READY) return Optional.of("草稿还在导入，稍等片刻");
        var last = publishes.get(id);
        if (publishing(id)) return Optional.of("这个草稿正在发布");
        if (pastes.containsKey(id)) return Optional.of("草稿正在贴入建筑，完成后再发布");
        var name = newName == null ? "" : newName.strip();
        var named = draft;
        if (!name.isEmpty() && !name.equals(draft.name())) {
            try { named = draft.withName(name); }
            catch (IllegalArgumentException invalid) { return Optional.of(invalid.getMessage()); }
        }
        var level = openLevel(draft);
        if (level == null) return Optional.of("草稿正在保存，稍后再试");
        if (named != draft) {
            drafts.put(id, named);
            persist(named);
            LOGGER.info("{} 把草稿 {} 从「{}」改名为「{}」", actor.getScoreboardName(), id, draft.name(), name);
        }
        if (last != null) StatusBars.hideEverywhere(server, last.bar);
        publishes.put(id, new PublishJob(named, actor.getUUID(), level, HardRushProperties.lobbyMaxSize(), packs(), io, ProfileLookup.of(server)));
        LOGGER.info("{} 开始发布草稿 {}", actor.getScoreboardName(), id);
        return Optional.empty();
    }

    /**
     * What a publish book showed its holder when they opened it: the credits and description as an unchanged book
     * reads back ({@link #shown}), each credits line to the credit it showed ({@link PublishBookText#shownLines}), and
     * who had taken part in the draft then.
     */
    private record BookOpening(String draftId, PackCredits credits, Map<String, Credit> lines, Set<UUID> participants, String description) {
        static BookOpening of(Draft draft) {
            var lines = PublishBookText.shownLines(draft.credited());
            var shown = shown(draft, lines);
            return new BookOpening(draft.id(), shown.credits(), lines, Set.copyOf(participantIds(draft)), shown.description());
        }
    }

    /**
     * {@code player} right-clicked the publish book as a book and quill, so their client opens it now: what it shows
     * is remembered until they open it again or leave the draft, for {@link #editPublishBook} to tell what they
     * changed. Server thread.
     */
    public void openedPublishBook(ServerPlayer player) {
        var draft = buildingIn(player).orElse(null);
        if (draft == null || !HardRushPermissions.isWorkshopAdmin(player)) { bookOpenings.remove(player.getUUID()); return; }
        bookOpenings.put(player.getUUID(), BookOpening.of(draft));
    }

    /**
     * The credits and description of {@code draft}'s publish book as reading it back unchanged gives them, each
     * credit still exactly the one it was ({@code lines}).
     */
    private static PublishBookText.Parsed shown(Draft draft, Map<String, Credit> lines) {
        return PublishBookText.parse(PublishBookText.pages("", draft.credited(), draft.look().description()), lines);
    }

    private static List<UUID> participantIds(Draft draft) { return draft.participants().stream().map(Draft.Participant::id).toList(); }

    /**
     * A workshop administrator closed the publish book of the draft they build in without signing: the credits and
     * the description pages are read ({@link PublishBookText#parse}; page 1 is the server's own explanation), and only
     * what the player changed since opening the book ({@link #openedPublishBook}) is saved, so two administrators
     * editing at once do not undo each other, and credits edited from a book opened before somebody first joined still
     * add them. Without a record of the opening, the draft as it is now is what was shown. Saved for the next publish
     * even while one runs. Anybody else's book changes nothing. Server thread.
     */
    public void editPublishBook(ServerPlayer player, List<String> pages) {
        var draft = buildingIn(player).orElse(null);
        if (draft == null || !HardRushPermissions.isWorkshopAdmin(player)) return;
        var opening = bookOpenings.get(player.getUUID());
        if (opening == null || !opening.draftId().equals(draft.id())) opening = BookOpening.of(draft);
        // A line exactly as shown is the credit it showed, whole; a changed line that reads as one shown before takes
        // that player again: the book never shows UUIDs.
        var parsed = PublishBookText.parse(pages, opening.lines());
        var updated = draft;
        var credits = DraftCredits.reconcile(parsed.credits(), opening.credits());
        if (!credits.equals(opening.credits())) updated = updated.withCredits(DraftCredits.edited(credits, opening.participants()));
        if (!Objects.equals(parsed.description(), opening.description())) updated = updated.withLook(updated.look().withDescription(parsed.description()));
        if (!updated.equals(draft)) {
            drafts.put(draft.id(), updated);
            persist(updated);
        }
        if (!parsed.notes().isEmpty()) Notices.personal(player, "发布书已保存 · " + String.join("；", parsed.notes()));
    }

    /**
     * A workshop administrator signed the publish book of the draft they build in: the pages are saved as by
     * {@link #editPublishBook}, the title names the lobby ({@link PublishBookText#signedName}) and publishing starts.
     * Returns why it does not; the caller tells the player. A refused signature keeps the pages but not the title.
     * Server thread.
     */
    public Optional<String> signPublishBook(ServerPlayer player, String title, List<String> pages) {
        editPublishBook(player, pages);
        var draft = buildingIn(player).orElse(null);
        if (draft == null) return Optional.of("只能在工坊里签名发布");
        if (!HardRushPermissions.isWorkshopAdmin(player)) return Optional.of(NEEDS_ADMIN);
        var result = checks.result(draft.id()).orElse(null);
        if (result == null) return Optional.of("还在检查，稍等再签名");
        if (!result.blocking().isEmpty()) return Optional.of("还有 " + result.blocking().size() + " 项问题挡着发布，先按验收清单处理");
        return publish(player, draft.id(), PublishBookText.signedName(title, draft.name()));
    }

    /**
     * Whether the draft's next publish starts a new lobby (a new id from v1) instead of continuing its pack (workshop
     * administrators); returns why it cannot.
     */
    public Optional<String> setNewLobby(ServerPlayer actor, String id, boolean newLobby) {
        if (!HardRushPermissions.isWorkshopAdmin(actor)) return Optional.of(NEEDS_ADMIN);
        var draft = drafts.get(id);
        if (draft == null) return Optional.of("草稿不存在了");
        if (draft.packId() == null) return Optional.of("这份草稿还没有可以沿用的大厅包");
        if (publishing(id)) return Optional.of(PUBLISHING);
        if (draft.newLobby() == newLobby) return Optional.empty();
        var updated = draft.withNewLobby(newLobby);
        drafts.put(id, updated);
        persist(updated);
        return Optional.empty();
    }

    /** Clicking "现在安装" after a publish: payload is the library file name. A click is a request, so all is checked again. */
    private static void installClicked(ServerPlayer player, String ignored, Optional<Tag> payload) {
        var file = payload.flatMap(Tag::asString).orElse(null);
        if (file == null) return;
        if (!HardRushPermissions.isWorkshopAdmin(player)) { Notices.refuse(player, NEEDS_ADMIN); return; }
        var workshop = SERVICES.get(player.level().getServer());
        if (workshop == null) { Notices.refuse(player, "工坊只在比赛模式下开放"); return; }
        if (!workshop.libraryPacks().contains(file)) { Notices.refuse(player, "大厅包已经不在包库里了"); return; }
        var result = LobbyAdmin.install(workshop.server, workshop.packs().resolve(file), player);
        if (result.accepted()) Notices.hint(player, result.message()); else Notices.refuse(player, result.message());
    }
    private static final String INSTALL_CLICK = "workshop_install";
    static { DialogClicks.registerWithPayload(INSTALL_CLICK, Workshop::installClicked); }

    /** A clickable "现在安装" for {@code file} in the pack library. */
    private static Component installLink(String file) {
        return Component.literal("[现在安装]").withStyle(style -> style.withColor(ChatFormatting.GOLD).withBold(true).withItalic(false)
                .withClickEvent(new ClickEvent.Custom(DialogClicks.id(INSTALL_CLICK, "pack"), Optional.of(StringTag.valueOf(file))))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("换成这个大厅；本轮回到准备阶段时切换"))));
    }

    /**
     * {@code draft} continuing the pack {@code packId} at {@code version}: as its next version, crediting the pack's
     * authors and co-authors as they were, the draft's builders after them as co-authors, or as a new lobby built on it.
     */
    private static Draft continuing(Draft draft, String packId, int version, PackCredits credits, boolean newLobby) {
        var updated = draft.withPack(packId, version).withNewLobby(newLobby);
        return newLobby ? updated : updated.withCredits(DraftCredits.seeded(credits));
    }

    /** The light check found the draft's first central landing: builders arrive there from now on. */
    void updateEntry(String id, dev.hardrush.core.lobby.plan.Point entry) {
        var draft = drafts.get(id);
        if (draft == null) return;
        var updated = draft.withEntry(entry);
        drafts.put(id, updated);
        persist(updated);
    }

    /** Short names for drafts made from files: the file name without its extension, at most 32 characters. */
    private static String displayName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        var base = dot > 0 ? fileName.substring(0, dot) : fileName;
        return base.length() > 32 ? base.substring(0, 32) : base;
    }

    // ---- Lifecycle -----------------------------------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        var workshop = SERVICES.get(server);
        if (workshop != null) workshop.tick();
    }

    private void tick() {
        throttle.expire();
        if (loading != null) {
            if (!loading.isDone()) return;
            try {
                var listing = loading.join();
                drafts.putAll(listing.drafts());
                for (var id : listing.directories()) if (!listing.drafts().containsKey(id)) retired.add(id);
            } catch (RuntimeException error) {
                LOGGER.error("工坊草稿读取失败", error);
                failure = "工坊草稿读取失败：" + error.getMessage();
            }
            loading = null;
        }
        tickImports();
        tickPastes();
        tickPublishes();
        tickBuilders();
        WorkshopTable.tick(server);
        checks.tick(this, server.getTickCount());
        view.tick(this, server.getTickCount());
        markerPreview.tick(this, server.getTickCount());
        tickDimensions();
    }

    private void tickPastes() {
        for (var id : List.copyOf(pastes.keySet())) {
            var job = pastes.get(id);
            var paster = pasters.get(id);
            var player = paster == null ? null : server.getPlayerList().getPlayer(paster);
            boolean done;
            try { done = job.tick(); }
            catch (RuntimeException error) {
                LOGGER.warn("草稿 {} 贴入建筑失败", id, error);
                job.cancel();
                pastes.remove(id); pasters.remove(id);
                if (player != null) Notices.personal(player, "贴入建筑失败：" + error.getMessage());
                continue;
            }
            if (!done) continue;
            pastes.remove(id); pasters.remove(id);
            if (player != null) {
                var notes = job.content().notes();
                Notices.personal(player, "建筑已贴入" + (notes.isEmpty() ? "" : " · " + String.join("；", notes)));
            }
        }
    }

    private void tickPublishes() {
        for (var entry : List.copyOf(publishes.entrySet())) {
            var id = entry.getKey();
            var job = entry.getValue();
            // A finished job stays for the draft page; there is nothing left to tick or show on the bar.
            if (job.finished()) continue;
            try { job.tick(); }
            catch (RuntimeException error) {
                LOGGER.error("草稿 {} 发布出错", id, error);
                job.cancel();
            }
            var publisher = server.getPlayerList().getPlayer(job.publisher);
            var name = draft(id).map(Draft::name).orElse(id);
            if (!job.finished()) {
                job.bar.setName(Component.literal("发布「" + name + "」· " + job.progress()));
                job.bar.setProgress(job.fraction());
                if (publisher != null) StatusBars.show(publisher, StatusBars.Slot.PERSONAL, job.bar);
                continue;
            }
            StatusBars.hideEverywhere(server, job.bar);
            if (job.stage() == PublishJob.Stage.DONE) {
                var published = job.published();
                var file = published.file().getFileName().toString();
                // The draft continues what it was just published as, a new lobby's id included, and remembers whom the
                // credits turned out to be, so the next publish need not look them up again.
                draft(id).ifPresent(d -> {
                    var updated = d.withPack(published.packId(), published.version()).withCredits(d.credits().withIdentities(job.credits()));
                    drafts.put(id, updated);
                    persist(updated);
                });
                LOGGER.info("草稿 {} 已发布为 {}", id, file);
                if (publisher != null) {
                    var message = Notices.format("草稿 " + Notices.key(name) + " 已发布为 " + Notices.key(file) + " ").copy().append(installLink(file));
                    if (!job.warnings().isEmpty())
                        message.append(Notices.format("\n提醒（不影响发布）：\n· " + String.join("\n· ", PublishJob.shown(job.warnings()))));
                    var unfound = job.unfound();
                    if (!unfound.isEmpty())
                        message.append(Notices.format("\n这些署名没找到对应的玩家，会显示默认皮肤：" + String.join("、", unfound)));
                    publisher.sendSystemMessage(message);
                }
            } else if (publisher != null) {
                Notices.personal(publisher, "草稿 " + Notices.key(name) + " 没能发布：\n· " + String.join("\n· ", PublishJob.shown(job.errors())));
            }
        }
    }

    private void tickImports() {
        for (var id : List.copyOf(imports.keySet())) {
            var job = imports.get(id);
            boolean done;
            try { done = job.tick(); }
            catch (RuntimeException error) {
                LOGGER.warn("草稿 {} 导入失败", id, error);
                var draft = drafts.get(id);
                var importer = importers.get(id);
                var player = importer == null ? null : server.getPlayerList().getPlayer(importer);
                discard(id);
                if (player != null) Notices.personal(player, "草稿 " + Notices.key(draft == null ? id : draft.name()) + " 没能建好：" + error.getMessage());
                continue;
            }
            if (!done) continue;
            imports.remove(id);
            var content = job.content();
            var ready = drafts.get(id).ready();
            if (content.center() != null) {
                ready = ready.withBorder(content.center().x(), content.center().z(), DraftImport.diameterFor(ready.borderDiameter(), content.bounds(), HardRushProperties.lobbyMaxSize()));
                var border = level(id).map(ServerLevel::getWorldBorder).orElse(null);
                if (border != null) {
                    border.setCenter(content.center().x(), content.center().z());
                    border.setSize(ready.borderDiameter());
                }
            }
            if (content.entry() != null) ready = ready.withEntry(content.entry());
            // A draft from a pack continues it, as its next version or as a new lobby built on it, as chosen when the
            // draft was made: the current lobby's was set then, a library pack's is only known now. A pack the mod
            // ships keeps its id to the mod; a draft from it starts a lobby of its own. The draft is still IMPORTING
            // here, so nobody has entered it or opened its book yet: nothing set meanwhile is overwritten.
            var pack = content.manifest();
            if (pack != null && ready.packId() == null) {
                ready = BundledPacks.ships(pack.id()) ? ready.withNewLobby(false)
                        : continuing(ready, pack.id(), pack.version(), pack.credits(), ready.newLobby());
            }
            // Its icon and description come along too, unless a builder already chose them while it was importing.
            if (pack != null && ready.look().equals(dev.hardrush.core.lobby.plan.PackLook.NONE)) {
                try { ready = ready.withLook(pack.look()); }
                catch (IllegalArgumentException ignored) { /* an installed copy was checked already; keep the draft's */ }
            }
            drafts.put(id, ready);
            persist(ready);
            var importer = importers.remove(id);
            var player = importer == null ? null : server.getPlayerList().getPlayer(importer);
            if (player != null) Notices.personal(player, "草稿 " + Notices.key(ready.name()) + " 已建好 · 右键营地里的「大厅工坊」制图台进入"
                    + (content.notes().isEmpty() ? "" : "\n· " + String.join("\n· ", content.notes())));
        }
    }

    /** Drops a draft: its import, its dimension and its files. Builders must have left. */
    private void discard(String id) {
        drafts.remove(id);
        retired.add(id);
        importers.remove(id);
        var job = imports.remove(id);
        if (job != null) job.cancel();
        var paste = pastes.remove(id);
        pasters.remove(id);
        if (paste != null) paste.cancel();
        var publish = publishes.remove(id);
        if (publish != null) {
            publish.cancel();
            StatusBars.hideEverywhere(server, publish.bar);
            var publisher = server.getPlayerList().getPlayer(publish.publisher);
            if (publisher != null && !publish.finished()) Notices.personal(publisher, "草稿已被删除，发布已取消");
        }
        checks.forget(server, id);
        var o = open.remove(id);
        boolean registered = server.getLevel(LobbyDimension.workshopKey(id)) != null;
        if (registered && o != null) o.handle.delete();
        // Fantasy deletes a registered dimension's files itself; ours are only the draft's own then.
        io.execute(() -> {
            try {
                if (registered) storage.deleteDraftDirectory(id); else storage.delete(id);
            } catch (IOException e) { LOGGER.error("删除草稿 {} 的文件失败", id, e); }
        });
    }

    private void tickBuilders() {
        // A book opened elsewhere, or by somebody gone, says nothing about the next edit.
        bookOpenings.entrySet().removeIf(entry -> {
            var player = server.getPlayerList().getPlayer(entry.getKey());
            return player == null || buildingIn(player).filter(d -> d.id().equals(entry.getValue().draftId())).isEmpty();
        });
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            var key = profiles.buildingLevel(player).orElse(null);
            if (key == null) continue;
            var reason = leaveReason(player);
            if (reason.isPresent()) {
                leave(player, reason.get() + " · 已回到营地");
                continue;
            }
            if (PlayerProfiles.building(player)) {
                var id = draftId(key).orElse("");
                Toolkit.keep(player, missingTools, checks.book(this, id, player, HotbarBooks.Book.CHECKLIST), checks.book(this, id, player, HotbarBooks.Book.PUBLISH));
            }
            // Nobody dies in a workshop; a fall into the void ends back at the entry.
            if (player.level().dimension().equals(key) && player.getY() < player.level().getMinY() - VOID_MARGIN) {
                var draft = buildingIn(player).orElse(null);
                var at = draft == null ? DEFAULT_ENTRY : entryPoint(draft);
                player.teleportTo(player.level(), at.x, at.y, at.z, Set.of(), player.getYRot(), player.getXRot(), true);
                player.setDeltaMovement(Vec3.ZERO);
                player.resetFallDistance();
            }
        }
    }

    /** A job still reads or writes the draft's world, so it stays open without builders. */
    private boolean busy(String id) {
        var publish = publishes.get(id);
        return imports.containsKey(id) || pastes.containsKey(id) || publish != null && switch (publish.stage()) {
            case LOADING, SCANNING, CAPTURING -> true;
            default -> false;
        };
    }

    private void tickDimensions() {
        for (var it = open.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            var o = entry.getValue();
            var level = o.handle.asLevel();
            if (o.closing) {
                if (server.getLevel(level.dimension()) == null) it.remove();
                continue;
            }
            if (busy(entry.getKey()) || !level.players().isEmpty()) { o.idle = 0; continue; }
            // Saved as soon as the last builder leaves; unloaded once it stays empty.
            if (o.idle++ == 0) level.save(null, true, false);
            if (o.idle >= IDLE_UNLOAD_TICKS) {
                o.closing = true;
                checks.forgetFloors(entry.getKey());
                o.handle.unload();
            }
        }
    }

    /** Before the profile service seals bodies on stop: every builder goes back; unfinished imports restart next time. */
    public static void stop(MinecraftServer server) {
        var workshop = SERVICES.remove(server);
        if (workshop == null) return;
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            try { workshop.profiles.stopBuilding(player); }
            catch (RuntimeException error) { LOGGER.error("停服时送回建设者 {} 失败", player.getScoreboardName(), error); }
        }
        for (var job : workshop.imports.values()) job.cancel();
        for (var job : workshop.pastes.values()) job.cancel();
        for (var job : workshop.publishes.values()) { job.cancel(); StatusBars.hideEverywhere(server, job.bar); }
        workshop.io.shutdown();
        try {
            if (!workshop.io.awaitTermination(10, TimeUnit.SECONDS)) LOGGER.warn("工坊文件写入未在停服前完成");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    // ---- Internals -----------------------------------------------------------------------------------------------

    private String nextId() {
        for (int n = 1; ; n++) {
            var id = "draft" + n;
            if (!drafts.containsKey(id) && !retired.contains(id)) return id;
        }
    }

    private void persist(Draft draft) {
        io.execute(() -> {
            try { storage.write(draft); }
            catch (IOException e) {
                LOGGER.error("保存草稿 {} 失败", draft.id(), e);
                server.execute(() -> Notices.workshopAdmins(server, "保存草稿 " + draft.id() + " 失败：" + e.getMessage()));
            }
        });
    }

    /** Opens the draft's dimension with its border and entry; null while an unload of it is still under way. */
    private ServerLevel openLevel(Draft draft) {
        var o = open.get(draft.id());
        var key = LobbyDimension.workshopKey(draft.id());
        if (o != null && o.closing) {
            // Reopening while Fantasy's queued unload is pending would let that unload run on the reopened level.
            if (server.getLevel(key) != null) return null;
            open.remove(draft.id());
            o = null;
        }
        if (o == null) {
            var handle = LobbyDimension.open(server, key);
            var level = handle.asLevel();
            var border = level.getWorldBorder();
            border.setCenter(draft.borderCenterX(), draft.borderCenterZ());
            border.setSize(draft.borderDiameter());
            LobbyDimension.spawn(level, BlockPos.containing(entryPoint(draft)));
            o = new Open(handle);
            open.put(draft.id(), o);
        }
        o.idle = 0;
        return o.handle.asLevel();
    }
}
