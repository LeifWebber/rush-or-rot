package dev.rushorrot.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.Difficulty;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.PackedClockStates;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRuleMap;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.saveddata.WeatherData;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.storage.LevelData;
import xyz.nucleoid.fantasy.RuntimeClockManager;
import xyz.nucleoid.fantasy.RuntimeLevel;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;
import xyz.nucleoid.fantasy.RuntimeLevelData;

/**
 * A lobby dimension ({@link LobbyDimension}): the installed camp, a workshop draft ({@link DraftLevel}) or a temporary
 * one. It is a world of its own beside the round's worlds and the other lobby dimensions (issues 145, 146, 148):
 * nothing done in it changes another world's environment or maps, and nothing done elsewhere changes its own.
 * <p>Its weather, clocks, difficulty and game rules are saved with the dimension under its own {@code data/}, so a
 * restart keeps them and deleting the dimension takes them along:
 * <ul>
 * <li>{@code minecraft:weather}: its {@link WeatherData}, as round worlds keep theirs;</li>
 * <li>{@code rush_or_rot:lobby_clocks}: its clocks, ticked by this level and advancing only while its own
 * {@code advance_time} is on;</li>
 * <li>{@code rush_or_rot:lobby_game_rules}: its rules;</li>
 * <li>{@code rush_or_rot:lobby_environment}: its difficulty.</li>
 * </ul>
 * Each missing file (a new dimension, or a file lost on its own) brings only its own defaults: clocks at noon, clear
 * weather, peaceful, the rules of {@link LobbyDimension}'s configuration (day and weather standing still, no nether
 * portals); the files that are there are kept as saved. A pack's environment is applied on top by
 * {@link LobbyEnvironment#apply}.
 * <p>Maps (issue 148): vanilla keeps every map in the server's storage whatever level it was drawn in, so a
 * {@code filled_map} with a round's map id (given by command in a draft, or framed in a pack from a stranger) would
 * show that round's terrain here, and marking it here (a frame, a banner) would write into the round's map. Here a map
 * id means this dimension's map or none; the data is saved under the dimension's {@code data/minecraft/maps/}.
 * The pictures of a pack's framed maps (issue 151) arrive as maps of this dimension under ids taken fresh from the
 * server ({@code PackMapIO.place}), so they are deleted with it too.
 * <p>Thunder: a storm here is for the eye. Real bolts would set a camp nobody can repair on fire, weather copper and
 * charge rods; {@link #tickThunder} sends bolts only clients see instead.
 */
// TODO: [Refactor] The map isolation leans on 26.3 reaching map data only through ServerLevel.getMapData/setMapData
// (MapItem, ServerPlayer.synchronizeSpecialItemUpdates, ServerEntity, ItemFrame, CartographyTableMenu, the map
// recipes and ExplorationMapFunction all pass the level they are in). After a Minecraft upgrade check that nothing
// reads MinecraftServer.getDataStorage() for maps directly.
public class LobbyLevel extends RuntimeLevel implements IndependentWorldEnvironment {
    private static final SavedDataType<GameRuleMap> RULES = new SavedDataType<>(Identifier.parse("rush_or_rot:lobby_game_rules"),
            GameRuleMap::of, GameRuleMap.CODEC, DataFixTypes.SAVED_DATA_GAME_RULES);
    private static final SavedDataType<Settings> SETTINGS = new SavedDataType<>(Identifier.parse("rush_or_rot:lobby_environment"),
            () -> new Settings(Difficulty.PEACEFUL), Settings.CODEC, null);
    /** One visual bolt per this many ticks of thunder on average, about what a vanilla storm drops within sight. */
    static final int THUNDER_INTERVAL_TICKS = 240;
    /** How far from a player a visual bolt may fall, horizontally. */
    static final int THUNDER_RANGE = 96;

    private final RuntimeLevelConfig config;
    private final Settings settings;
    private final GameRules rules;
    private final RuntimeClockManager clocks;
    private BlockPos spawn;

    LobbyLevel(MinecraftServer server, ResourceKey<Level> key, RuntimeLevelConfig config, Style style) {
        super(server, key, config, style);
        this.config = config;
        var storage = getDataStorage();
        // Each file stands on its own: a missing one gets its defaults, the others stay as saved.
        var saved = storage.get(SETTINGS);
        if (saved == null) {
            saved = new Settings(Difficulty.PEACEFUL);
            storage.set(SETTINGS, saved);
        }
        settings = saved;
        config.setDifficulty(settings.difficulty);

        // Asked before GameRules fills the map with vanilla's defaults, after which it is never empty.
        boolean rulesMissing = storage.get(RULES) == null;
        var savedRules = storage.computeIfAbsent(RULES);
        var own = new GameRules(server.getWorldData().enabledFeatures(), savedRules);
        // Fantasy's rules: vanilla's defaults with the lobby configuration on top.
        if (rulesMissing) own.setAll(super.getGameRules(), null);
        rules = own;

        BooleanSupplier advance = () -> getGameRules().get(GameRules.ADVANCE_TIME);
        var clockType = new SavedDataType<>(Identifier.parse("rush_or_rot:lobby_clocks"),
                () -> new RuntimeClockManager(PackedClockStates.EMPTY, advance),
                PackedClockStates.CODEC.xmap(states -> new RuntimeClockManager(states, advance), RuntimeClockManager::packState), null);
        boolean clocksMissing = storage.get(clockType) == null;
        clocks = storage.computeIfAbsent(clockType);
        clocks.init(server);
        if (clocksMissing) dayClock().ifPresent(clock -> clocks.moveToTimeMarker(clock, ClockTimeMarkers.NOON));
        followOwnEnvironment();
    }

    /**
     * ServerLevel's constructor binds the day and moon timelines and the spawn flags to Fantasy's placeholder clock and
     * rules, before this level has its own. The camp's beds follow their own rule while this is the camp
     * ({@link CampSleep#layer}).
     */
    // TODO: [Refactor] Same as RoundRuntimeLevel.followRound: depends on what 26.3's ServerLevel constructor reads from
    // clockManager() and getGameRules(). After a Minecraft or Fantasy upgrade check those reads again.
    @SuppressWarnings("deprecation")
    private void followOwnEnvironment() {
        var environment = EnvironmentAttributeSystem.builder().addDefaultLayers(this);
        CampSleep.layer(environment, this);
        setEnvironmentAttributes(environment.build());
        updateSkyBrightness();
        setSpawnSettings(isSpawningMonsters());
    }

    /** Where vanilla respawns and joins land in this dimension. */
    void spawn(BlockPos spawn) { this.spawn = spawn.immutable(); }

    @Override public LevelData.RespawnData getRespawnData() {
        return spawn == null ? super.getRespawnData() : LevelData.RespawnData.of(dimension(), spawn, 0, 0);
    }

    // ---- Environment ---------------------------------------------------------------------------------------------

    /** The clock {@code /time} without {@code of} moves here: the overworld's day. */
    public Optional<Holder<WorldClock>> dayClock() { return dimensionType().defaultClock(); }

    /** Sets this dimension's own difficulty, saved with it. The caller tells the players. */
    public void setOwnDifficulty(Difficulty difficulty) {
        config.setDifficulty(difficulty);
        settings.difficulty = difficulty;
        settings.setDirty();
    }

    @Override public GameRules getGameRules() { return rules == null ? super.getGameRules() : rules; }

    // TODO: [Refactor] A night skipped by sleepers here moves only this dimension's clock because Fantasy
    // (ServerLevelMixin.onTickMoveToTimeMarkerWakeUp, 0.8.4+26.3) wraps 26.3's ServerLevel.tick call to
    // MinecraftServer.clockManager().moveToTimeMarker(clock, WAKE_UP_FROM_SLEEP) and sends a RuntimeLevel's to this
    // override instead; vanilla would move the server's clock, the overworld's day and every level sharing it. This
    // class cannot redirect that call on its own short of a mixin of ours. After a Fantasy or Minecraft upgrade check
    // that the wrap still exists and still matches; WorkshopDraftScopeSteps.sleepSkipsOnlyTheDraftsNight (gametest)
    // fails if it does not.
    @Override public ServerClockManager clockManager() { return clocks == null ? super.clockManager() : clocks; }

    @Override public WeatherData getWeatherData() { return getDataStorage().computeIfAbsent(WeatherData.TYPE); }

    @Override protected void tickTime() {
        if (clocks == null) { super.tickTime(); return; }
        ((RuntimeLevelData) getLevelData()).setGameTime(getServer().overworld().getGameTime());
        clocks.tickFromLevel(this);
    }

    /**
     * Vanilla calls this for every ticking chunk near a player and drops a real bolt once in 100000 calls. Here the
     * storm keeps its sight and sound and loses its teeth: now and then a bolt that exists only on the clients in this
     * dimension, somewhere around one of them.
     */
    // TODO: [Refactor] Replaces 26.3's ServerLevel.tickThunder whole, the skeleton trap included (lobby dimensions do
    // not spawn mobs). After a Minecraft upgrade check that it is still the only place weather drops lightning.
    @Override public void tickThunder(LevelChunk chunk) {}

    @Override public void tick(java.util.function.BooleanSupplier haveTime) {
        super.tick(haveTime);
        if (!isThundering() || players().isEmpty() || random.nextInt(THUNDER_INTERVAL_TICKS) != 0) return;
        var near = players().get(random.nextInt(players().size()));
        int x = near.getBlockX() + random.nextInt(2 * THUNDER_RANGE + 1) - THUNDER_RANGE;
        int z = near.getBlockZ() + random.nextInt(2 * THUNDER_RANGE + 1) - THUNDER_RANGE;
        // Over the void the heightmap is the dimension's floor; the bolt is drawn up to the sky from wherever it stands.
        int y = hasChunk(x >> 4, z >> 4) ? getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) : getMinY();
        var bolt = new LightningBolt(EntityTypes.LIGHTNING_BOLT, this);
        bolt.setPos(x + .5, y, z + .5);
        var packet = dev.rushorrot.notice.ClientEffects.lightning(bolt);
        for (var player : players()) player.connection.send(packet);
    }

    // ---- Maps ----------------------------------------------------------------------------------------------------

    @Override public MapItemSavedData getMapData(MapId id) { return getDataStorage().get(MapItemSavedData.type(id)); }

    @Override public void setMapData(MapId id, MapItemSavedData data) { getDataStorage().set(MapItemSavedData.type(id), data); }

    /**
     * Ids stay the server's: a client keeps the maps it was sent by id across dimension changes and is sent a whole
     * map only once per player object, so a draft's map 3 and a round's map 3 would show each other's picture. A map
     * made here uses up a server id; its data stays here.
     */
    @Override public MapId getFreeMapId() { return super.getFreeMapId(); }

    /**
     * A map id is counted in the server's storage and the map kept in this dimension's, and a flushing save writes
     * only the latter. Were the server to crash before its next autosave, the counter would fall back behind maps
     * already on disk here and hand their ids out again, to a round's map or another lobby's, and clients would mix
     * the pictures up. So whenever this dimension is flushed (an install's commit, a draft import, an unload) the
     * server's storage is flushed with it.
     */
    @Override public void save(net.minecraft.util.ProgressListener progress, boolean flush, boolean noSave) {
        super.save(progress, flush, noSave);
        if (flush && !noSave) getServer().getDataStorage().saveAndJoin();
    }

    /** What the dimension keeps beside its weather, clocks and rules. */
    private static final class Settings extends SavedData {
        static final Codec<Settings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Difficulty.CODEC.fieldOf("difficulty").forGetter(settings -> settings.difficulty)).apply(instance, Settings::new));
        Difficulty difficulty;
        Settings(Difficulty difficulty) { this.difficulty = difficulty; }
    }
}
