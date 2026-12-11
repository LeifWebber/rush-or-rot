package dev.rushorrot.lobby.workshop;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.lobby.pack.LobbyInstall;
import dev.rushorrot.lobby.pack.LobbyStorage;
import dev.rushorrot.lobby.pack.PackBiomeIO;
import dev.rushorrot.lobby.pack.PackException;
import dev.rushorrot.lobby.pack.PackLimits;
import dev.rushorrot.lobby.pack.PreparedPack;
import dev.rushorrot.lobby.pack.SanitizeMode;
import dev.rushorrot.lobby.pack.imports.SampleFiles;
import dev.rushorrot.world.LobbyEnvironment;
import dev.rushorrot.world.LobbyLevel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipFile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.storage.LevelResource;

/**
 * A building manifest's {@code environment} through the headless pack build (issue 152), with the build's own
 * {@link LobbyPackBuildGameTest.Job} on source directories written here: the same lobby built without an environment,
 * with a snowy midnight thunderstorm, and with a biome this server does not have. The snowy pack is then installed
 * into a dimension of its own, as {@code LobbyInstallGameTest} installs the default one.
 */
public final class LobbyPackEnvironmentGameTest {
    private static final PackEnvironment SNOWY_NIGHT = new PackEnvironment(18000, false, PackEnvironment.Weather.THUNDER, false);
    /** A running day and weather: the clock moves while the build scans, and the pack still says what was declared. */
    private static final PackEnvironment MOVING = new PackEnvironment(4 * 24000 + 13000, true, PackEnvironment.Weather.RAIN, true);

    /** GameTests tick unthrottled; chunk loading and file IO run on worker threads by wall clock. */
    @GameTest(maxTicks = 200_000)
    public void aManifestsEnvironmentIsBuiltIntoThePackAndInstalledWithIt(GameTestHelper test) {
        var server = test.getLevel().getServer();
        Path root;
        try {
            root = Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("ror-test").resolve("lobby-pack-environment-" + UUID.randomUUID()))
                    .toAbsolutePath().normalize();
            source(root, "plain", null);
            source(root, "snowy", "{\"time\": \"midnight\", \"weather\": \"thunder\", \"biome\": \"minecraft:snowy_plains\"}");
            source(root, "moving", "{\"time\": 109000, \"day_cycle\": true, \"weather\": \"rain\", \"weather_cycle\": true}");
            source(root, "typo", "{\"time\": \"midnight\", \"biome\": \"minecraft:snowy_plain\"}");
        } catch (IOException e) { throw new UncheckedIOException(e); }
        TestTeardown.atEnd(test, () -> deleteRecursively(root));
        var jobs = List.of("plain", "snowy", "moving", "typo").stream().map(id -> new LobbyPackBuildGameTest.Job(server, root.resolve(id))).toList();
        for (var job : jobs) TestTeardown.atEnd(test, job::close);

        int maxSize = RushOrRotProperties.lobbyMaxSize();
        var storage = new LobbyStorage(root.resolve("storage"));
        var key = ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("rush_or_rot_test", "lobby_" + UUID.randomUUID().toString().replace("-", "")));
        var install = new AtomicReference<LobbyInstall>();
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    boolean done = true;
                    for (var job : jobs) done &= job.tick();
                    test.assertTrue(done, "Building: " + String.join("；", jobs.stream().map(LobbyPackBuildGameTest.Job::progress).toList()));
                })
                .thenExecute(() -> {
                    // No environment declared: the pack is what the build made before manifests could declare one.
                    var plain = pack(test, root, "plain", maxSize);
                    test.assertValueEqual(plain.environment(), PackEnvironment.DEFAULT, "Without a declared environment the pack is noon, clear, standing still");
                    test.assertTrue(plain.biomes() == null && !entries(root.resolve("plain/out/plain-v1.rorlobby")).contains(PackBiomeIO.ENTRY),
                            "…and carries no biomes");
                    test.assertFalse(notes(root, "plain").contains("环境"), "…and its report says nothing of one: " + notes(root, "plain"));

                    // Declared: midnight, thunder, snowy plains over every chunk of the lobby; nothing else differs.
                    var snowy = pack(test, root, "snowy", maxSize);
                    test.assertValueEqual(snowy.environment(), SNOWY_NIGHT, "The pack carries the declared time and weather");
                    test.assertTrue(snowy.biomes() != null && snowy.biomes().uniform().equals(java.util.Optional.of("minecraft:snowy_plains")),
                            "…and the one declared biome: " + snowy.biomes());
                    test.assertValueEqual(snowy.biomes().problems(snowy.manifest().bounds()), List.<String>of(), "…over the lobby's chunks");
                    test.assertTrue(snowy.plan().equals(plain.plan()) && snowy.tiles().equals(plain.tiles()) && snowy.manifest().bounds().equals(plain.manifest().bounds()),
                            "An environment changes nothing of the lobby's blocks, markers or bounds");
                    test.assertTrue(notes(root, "snowy").contains("已按清单设置环境：时间 0 点（不流转）、雷暴（不变化）、群系 minecraft:snowy_plains"),
                            "The report says what was set: " + notes(root, "snowy"));

                    // A running day does not drift into the pack while the build scans and captures.
                    test.assertValueEqual(pack(test, root, "moving", maxSize).environment(), MOVING, "A moving day and weather are packed where they were declared");

                    // A biome this server does not have fails before anything is placed, as the manifest's mistake.
                    var typo = report(root, "typo");
                    test.assertFalse(typo.get("ok").getAsBoolean(), "An unknown biome is no pack");
                    var problems = typo.getAsJsonArray("problems");
                    test.assertValueEqual(problems.size(), 1, "One problem: " + problems);
                    var problem = problems.get(0).getAsJsonObject();
                    test.assertTrue(problem.get("kind").getAsString().equals("IMPORT") && problem.get("severity").getAsString().equals("error")
                            && problem.get("message").getAsString().contains("build.ror.json 有误：environment.biome 的 minecraft:snowy_plain 不是本服务端已知的群系"),
                            "…reported as the manifest's mistake: " + problem);
                    test.assertTrue(typo.get("pack").isJsonNull() && typo.get("bounds").isJsonNull(), "…with nothing built");

                    install.set(new LobbyInstall(server, storage, LobbyInstall.Source.file(root.resolve("snowy/out/snowy-v1.rorlobby")), 1, key, maxSize, OptionalInt.empty()));
                })
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.get().tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing the snowy pack: " + install.get().placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The snowy pack installs: " + outcome.get());
                    try {
                        var level = (LobbyLevel) done.handle().asLevel();
                        test.assertValueEqual(LobbyEnvironment.capture(level), SNOWY_NIGHT, "The installed camp stands at midnight in a thunderstorm");
                        test.assertTrue(level.isThundering(), "…thundering at once");
                        var landing = done.installation().plan().points(LobbyFunction.LANDING_CENTRAL).getFirst().cell();
                        var feet = new BlockPos(landing.x(), landing.y(), landing.z());
                        test.assertValueEqual(level.getBiome(feet).unwrapKey().orElseThrow().identifier().toString(), "minecraft:snowy_plains", "…in snowy plains");
                        test.assertValueEqual(level.getBiome(feet).value().getPrecipitationAt(feet, level.getSeaLevel()), Biome.Precipitation.SNOW,
                                "…so it snows where players arrive");
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                    }
                })
                .thenSucceed();
    }

    /** A source directory {@code <root>/<id>} as design 2.1 lays it out. */
    private static void source(Path root, String id, String environment) throws IOException {
        var directory = Files.createDirectories(root.resolve(id));
        Files.writeString(directory.resolve("lobby.json"), "{\"name\": \"环境测试\", \"authors\": [\"测试\"], \"version\": 1}");
        SampleFiles.write(directory, "build.schem", SampleFiles.lobbyBuilding());
        Files.writeString(directory.resolve("build.ror.json"), SampleFiles.lobbyManifest(environment));
    }

    private static JsonObject report(Path root, String id) {
        try {
            return JsonParser.parseString(Files.readString(root.resolve(id).resolve("out/report.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static String notes(Path root, String id) { return report(root, id).getAsJsonArray("notes").toString(); }

    /** The pack a build without problems wrote, read as an install reads it. */
    private static PreparedPack pack(GameTestHelper test, Path root, String id, int maxSize) {
        var report = report(root, id);
        test.assertTrue(report.get("ok").getAsBoolean() && report.getAsJsonArray("problems").isEmpty(), "The " + id + " lobby builds without a problem: " + report);
        try {
            return PreparedPack.read(LobbyInstall.Source.file(root.resolve(id).resolve(report.get("pack").getAsString())), PackLimits.forServer(maxSize), SanitizeMode.INSTALL);
        } catch (IOException | PackException e) { throw new IllegalStateException(e); }
    }

    private static List<String> entries(Path pack) {
        try (var zip = new ZipFile(pack.toFile())) {
            return zip.stream().map(java.util.zip.ZipEntry::getName).toList();
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static void deleteRecursively(Path directory) {
        try (var walk = Files.walk(directory)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A leftover test directory is harmless.
        }
    }
}
