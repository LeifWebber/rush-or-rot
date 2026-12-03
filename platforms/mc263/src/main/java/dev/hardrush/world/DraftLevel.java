package dev.hardrush.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.function.BooleanSupplier;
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
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRuleMap;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.saveddata.WeatherData;
import xyz.nucleoid.fantasy.RuntimeClockManager;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;
import xyz.nucleoid.fantasy.RuntimeLevelData;

/**
 * A workshop draft's dimension (issue 145): weather, clocks, difficulty and game rules of its own, saved with the
 * dimension under {@code dimensions/hardrush/workshop_<id>/data/}, so a restart keeps them and deleting the draft takes
 * them along. Packs are built from the draft's blocks and entities, never from these files, so a published lobby does
 * not carry them.
 * <ul>
 * <li>{@code minecraft:weather}: the draft's {@link WeatherData}, as round worlds keep theirs;</li>
 * <li>{@code hardrush:workshop_clocks}: its clocks, ticked by this level and advancing only while its own
 * {@code advance_time} is on;</li>
 * <li>{@code hardrush:workshop_game_rules}: its rules;</li>
 * <li>{@code hardrush:workshop_environment}: its difficulty.</li>
 * </ul>
 * Each missing file (a new draft, one from before drafts had an environment, or a file lost on its own) brings only its
 * own defaults: clocks at noon, clear weather, peaceful, the rules of {@link LobbyDimension}'s draft configuration (day
 * and weather standing still, no nether portals); the files that are there are kept as saved.
 */
public final class DraftLevel extends LobbyDimension.LobbyLevel implements IndependentWorldEnvironment {
    private static final SavedDataType<GameRuleMap> RULES = new SavedDataType<>(Identifier.parse("hardrush:workshop_game_rules"),
            GameRuleMap::of, GameRuleMap.CODEC, DataFixTypes.SAVED_DATA_GAME_RULES);
    private static final SavedDataType<Settings> SETTINGS = new SavedDataType<>(Identifier.parse("hardrush:workshop_environment"),
            () -> new Settings(Difficulty.PEACEFUL), Settings.CODEC, null);

    private final RuntimeLevelConfig config;
    private final Settings settings;
    private final GameRules rules;
    private final RuntimeClockManager clocks;

    DraftLevel(MinecraftServer server, ResourceKey<Level> key, RuntimeLevelConfig config, Style style) {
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
        // Fantasy's rules: vanilla's defaults with the draft configuration on top.
        if (rulesMissing) own.setAll(super.getGameRules(), null);
        rules = own;

        BooleanSupplier advance = () -> getGameRules().get(GameRules.ADVANCE_TIME);
        var clockType = new SavedDataType<>(Identifier.parse("hardrush:workshop_clocks"),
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
     * rules, before this level has its own.
     */
    // TODO: [Refactor] Same as RoundRuntimeLevel.followRound: depends on what 26.3's ServerLevel constructor reads from
    // clockManager() and getGameRules(). After a Minecraft or Fantasy upgrade check those reads again.
    @SuppressWarnings("deprecation")
    private void followOwnEnvironment() {
        setEnvironmentAttributes(EnvironmentAttributeSystem.builder().addDefaultLayers(this).build());
        updateSkyBrightness();
        setSpawnSettings(isSpawningMonsters());
    }

    /** The clock {@code /time} without {@code of} moves here: the overworld's day. */
    public Optional<Holder<WorldClock>> dayClock() { return dimensionType().defaultClock(); }

    /** Sets the draft's own difficulty, saved with it. The caller tells the players. */
    public void setOwnDifficulty(Difficulty difficulty) {
        config.setDifficulty(difficulty);
        settings.difficulty = difficulty;
        settings.setDirty();
    }

    @Override public GameRules getGameRules() { return rules == null ? super.getGameRules() : rules; }

    @Override public ServerClockManager clockManager() { return clocks == null ? super.clockManager() : clocks; }

    @Override public WeatherData getWeatherData() { return getDataStorage().computeIfAbsent(WeatherData.TYPE); }

    @Override protected void tickTime() {
        if (clocks == null) { super.tickTime(); return; }
        ((RuntimeLevelData) getLevelData()).setGameTime(getServer().overworld().getGameTime());
        clocks.tickFromLevel(this);
    }

    /** What the draft keeps beside its weather, clocks and rules. */
    private static final class Settings extends SavedData {
        static final Codec<Settings> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Difficulty.CODEC.fieldOf("difficulty").forGetter(settings -> settings.difficulty)).apply(instance, Settings::new));
        Difficulty difficulty;
        Settings(Difficulty difficulty) { this.difficulty = difficulty; }
    }
}
