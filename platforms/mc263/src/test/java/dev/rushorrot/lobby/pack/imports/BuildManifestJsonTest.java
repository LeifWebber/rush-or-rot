package dev.rushorrot.lobby.pack.imports;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.BuildManifest;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.PackEnvironment;
import dev.rushorrot.lobby.pack.PackException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildManifestJsonTest {
    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        // Flood materials are checked against the block registry.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** The design's example, every binding form once. */
    static final String EXAMPLE = """
            {
              "format": 1,
              "origin": [4, 2, 7],
              "update_shapes": true,
              "future_field": {"ignored": true},
              "markers": [
                {"function": "assembly", "as": "zone", "shape": "flood", "at": [20, 2, 30], "materials": ["minecraft:lime_wool"]},
                {"function": "courtyard", "as": "zone", "shape": "box", "at": [40, 3, 12], "box": [5, 4, 5]},
                {"function": "landing_central", "as": "point", "at": [24, 3, 24], "yaw": 180},
                {"function": "role_zombie", "as": "model", "at": [30, 3, 10], "yaw": 90, "note": "ignored"},
                {"function": "rules", "as": "click", "at": [22, 3, 20]},
                {"function": "ominous_vault", "as": "block", "at": [35, 3, 8]},
                {"function": "status", "as": "text", "at": [23, 4, 19]},
                {"function": "altar_pad", "as": "zone", "shape": "flood", "at": [1, 2, 3]}
              ],
              "signs": [
                {"at": [31, 4, 10], "front": ["右键模型", "选择僵尸"], "back": []},
                {"at": [32, 4, 10], "front": ["只写正面"]}
              ]
            }
            """;

    static BuildManifest parse(String json) throws PackException {
        return BuildManifestJson.parse(json.getBytes(StandardCharsets.UTF_8), "camp.ror.json");
    }

    static String refused(String json) {
        return assertThrows(PackException.class, () -> parse(json), json).getMessage();
    }

    /** A manifest with one marker entry. */
    static String marker(String entry) { return "{\"format\": 1, \"markers\": [{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0, 0]}, " + entry + "]}"; }
    static String sign(String entry) { return "{\"format\": 1, \"signs\": [" + entry + "]}"; }

    @Test void theDesignExampleParses() throws PackException {
        var m = parse(EXAMPLE);
        assertEquals(new Cell(4, 2, 7), m.origin());
        assertTrue(m.updateShapes());
        assertEquals(List.of(
                new BuildManifest.Marker(MarkerSpec.flood(LobbyFunction.ASSEMBLY, Set.of("minecraft:lime_wool")), new Cell(20, 2, 30), 0),
                new BuildManifest.Marker(MarkerSpec.box(LobbyFunction.COURTYARD, 5, 4, 5), new Cell(40, 3, 12), 0),
                new BuildManifest.Marker(MarkerSpec.simple(LobbyFunction.LANDING_CENTRAL, Binding.POINT), new Cell(24, 3, 24), 180),
                new BuildManifest.Marker(MarkerSpec.simple(LobbyFunction.ROLE_ZOMBIE, Binding.MODEL), new Cell(30, 3, 10), 90),
                new BuildManifest.Marker(MarkerSpec.simple(LobbyFunction.RULES, Binding.CLICK), new Cell(22, 3, 20), 0),
                new BuildManifest.Marker(MarkerSpec.simple(LobbyFunction.OMINOUS_VAULT, Binding.BLOCK), new Cell(35, 3, 8), 0),
                new BuildManifest.Marker(MarkerSpec.simple(LobbyFunction.STATUS, Binding.TEXT), new Cell(23, 4, 19), 0),
                new BuildManifest.Marker(MarkerSpec.flood(LobbyFunction.ALTAR_PAD, Set.of()), new Cell(1, 2, 3), 0)), m.markers());
        assertEquals(List.of(new BuildManifest.Sign(new Cell(31, 4, 10), List.of("右键模型", "选择僵尸"), List.of()),
                new BuildManifest.Sign(new Cell(32, 4, 10), List.of("只写正面"), null)), m.signs());
    }

    /** Issue #162: a box zone may name materials too, and they survive the marker's tags. */
    @Test void boxZonesTakeMaterials() throws PackException {
        var m = parse(marker("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"at\": [0, 1, 0], \"box\": [6, 4, 6],"
                + " \"materials\": [\"minecraft:oak_slab\", \"minecraft:oak_stairs\"]}"));
        var spec = m.markers().get(1).spec();
        assertEquals(MarkerSpec.box(LobbyFunction.ASSEMBLY, 6, 4, 6, Set.of("minecraft:oak_slab", "minecraft:oak_stairs")), spec);
        assertEquals(new MarkerTags.Ok(spec), MarkerTags.parseMarker(MarkerTags.format(spec)), "The placed marker reads back the same");
        var plain = parse(marker("{\"function\": \"courtyard\", \"as\": \"zone\", \"shape\": \"box\", \"at\": [0, 1, 0], \"box\": [1, 1, 1], \"materials\": []}"));
        assertEquals(MarkerSpec.box(LobbyFunction.COURTYARD, 1, 1, 1), plain.markers().get(1).spec(), "No materials: the whole box");
    }

    /** The gametest's sample: the building converts as described and its manifest stands over it. */
    @Test void theSampleManifestFitsTheSampleBuilding() throws IOException, PackException {
        var sample = SampleFiles.manifestBuilding();
        var result = StructureImports.read(SampleFiles.write(dir, "camp.schem", sample.tag()), StructureImportsTest.LIMITS);
        assertEquals(List.of(SampleFiles.MANIFEST_W, SampleFiles.MANIFEST_H, SampleFiles.MANIFEST_L), List.of(result.sizeX(), result.sizeY(), result.sizeZ()));
        var states = StructureImportsTest.states(result.tiles(), new Cell(0, 0, 0));
        assertEquals(sample.expected().states().size(), states.size());
        sample.expected().states().forEach((c, s) -> assertEquals(s, states.get(c), c.toString()));
        assertEquals(sample.expected().blockEntities(), StructureImportsTest.blockEntities(result.tiles(), new Cell(0, 0, 0)));
        var manifest = parse(SampleFiles.MANIFEST);
        assertEquals(SampleFiles.MANIFEST_ORIGIN, manifest.origin());
        assertEquals(7, manifest.markers().size());
        assertEquals(java.util.Optional.empty(), manifest.horizontalProblem(result.sizeX(), result.sizeZ()));
    }

    @Test void defaults() throws PackException {
        var m = parse("﻿{\"format\": 1.0}");
        assertEquals(new Cell(0, 0, 0), m.origin());
        assertFalse(m.updateShapes(), "Shapes stay as the author made them unless asked");
        assertTrue(m.markers().isEmpty() && m.signs().isEmpty());
    }

    static BuildManifest.Environment environment(String fields) throws PackException {
        return parse("{\"format\": 1, \"environment\": " + fields + "}").environment();
    }

    @Test void theEnvironmentIsThePacksFieldsWithNamedTimesAndOneBiome() throws PackException {
        assertNull(parse("{\"format\": 1}").environment(), "No environment declared, none applied");
        assertEquals(new BuildManifest.Environment(new PackEnvironment(18000, false, PackEnvironment.Weather.THUNDER, false), "minecraft:snowy_plains"),
                environment("{\"time\": \"midnight\", \"weather\": \"thunder\", \"biome\": \"minecraft:snowy_plains\"}"));
        // Every field is optional and then the default's: noon, clear, nothing moving, biomes left alone.
        assertEquals(new BuildManifest.Environment(PackEnvironment.DEFAULT, null), environment("{}"));
        // /time set's four names, as the overworld's day timeline places them.
        assertEquals(List.of(1000, 6000, 13000, 18000), List.of(environment("{\"time\": \"day\"}").settings().time(),
                environment("{\"time\": \"noon\"}").settings().time(), environment("{\"time\": \"night\"}").settings().time(),
                environment("{\"time\": \"midnight\"}").settings().time()));
        // A number is the clock's own ticks, the day within the moon's eight included.
        assertEquals(new BuildManifest.Environment(new PackEnvironment(4 * 24000 + 18000, true, PackEnvironment.Weather.RAIN, true), "terralith:cave/frostfire_caves"),
                environment("{\"time\": 114000, \"day_cycle\": true, \"weather\": \"rain\", \"weather_cycle\": true, \"biome\": \"terralith:cave/frostfire_caves\", \"later\": 1}"));
        assertEquals(0, environment("{\"time\": 0}").settings().time());
        assertEquals(191999, environment("{\"time\": 191999}").settings().time());
    }

    @Test void environmentRefusals() {
        assertTrue(refused("{\"format\": 1, \"environment\": \"night\"}").contains("environment 应当是 JSON 对象"));
        var named = refused("{\"format\": 1, \"environment\": {\"time\": \"dusk\"}}");
        assertTrue(named.contains("environment.time 应当是 day、noon、night、midnight 之一，或 0–191999 的整数：dusk"), named);
        assertTrue(refused("{\"format\": 1, \"environment\": {\"time\": 192000}}").contains("0–191999 的整数：192000"));
        assertTrue(refused("{\"format\": 1, \"environment\": {\"time\": -1}}").contains("0–191999 的整数：-1"));
        assertTrue(refused("{\"format\": 1, \"environment\": {\"time\": 6000.5}}").contains("environment.time 应当是整数"));
        assertTrue(refused("{\"format\": 1, \"environment\": {\"time\": true}}").contains("environment.time 应当是"));
        var weather = refused("{\"format\": 1, \"environment\": {\"weather\": \"snow\"}}");
        assertTrue(weather.contains("environment.weather 应当是 clear、rain、thunder 之一：snow"), weather);
        assertTrue(refused("{\"format\": 1, \"environment\": {\"weather\": 1}}").contains("environment.weather 应当是字符串"));
        assertTrue(refused("{\"format\": 1, \"environment\": {\"day_cycle\": \"yes\"}}").contains("environment.day_cycle 应当是 true 或 false"));
        assertTrue(refused("{\"format\": 1, \"environment\": {\"weather_cycle\": 1}}").contains("environment.weather_cycle 应当是 true 或 false"));
        var biome = refused("{\"format\": 1, \"environment\": {\"biome\": \"Snowy Plains\"}}");
        assertTrue(biome.contains("environment.biome 的 Snowy Plains 不是群系 id"), biome);
        assertTrue(refused("{\"format\": 1, \"environment\": {\"biome\": \"snowy_plains\"}}").contains("不是群系 id"), "The namespace is spelled out");
        assertTrue(refused("{\"format\": 1, \"environment\": {\"biome\": [\"minecraft:plains\"]}}").contains("environment.biome 应当是字符串"));
        assertTrue(refused("{\"format\": 1, \"update_shapes\": 1}").contains("update_shapes 应当是 true 或 false"));
    }

    @Test void theFileBesideTheBuildingIsFound() throws IOException, PackException {
        var building = dir.resolve("camp.schem");
        Files.writeString(building, "not read here");
        assertEquals(dir.resolve("camp.ror.json"), BuildManifestJson.besides(building));
        assertTrue(BuildManifestJson.readBesides(building).isEmpty(), "No manifest, no change");
        Files.writeString(dir.resolve("camp.ror.json"), EXAMPLE);
        assertEquals(parse(EXAMPLE), BuildManifestJson.readBesides(building).orElseThrow());

        Files.write(dir.resolve("camp.ror.json"), new byte[(int) BuildManifest.MAX_FILE_BYTES + 1]);
        assertTrue(assertThrows(PackException.class, () -> BuildManifestJson.readBesides(building)).getMessage().contains("太大"));
        Files.delete(dir.resolve("camp.ror.json"));
        Files.createDirectory(dir.resolve("camp.ror.json"));
        assertTrue(assertThrows(PackException.class, () -> BuildManifestJson.readBesides(building)).getMessage().contains("不是普通文件"));
    }

    @Test void fileLevelRefusals() {
        assertTrue(assertThrows(PackException.class, () -> BuildManifestJson.parse(new byte[] {'{', (byte) 0xC3, '}'}, "x"))
                .getMessage().contains("UTF-8"));
        assertTrue(refused("{\"format\": 1,").contains("不是合法的 JSON"));
        assertTrue(refused("[1]").contains("顶层应当是 JSON 对象"));
        assertTrue(refused("{}").contains("缺少 format"));
        assertTrue(refused("{\"format\": 2}").contains("不认识的 format 2"));
        assertTrue(refused("{\"format\": \"1\"}").contains("format 应当是整数"));
        assertTrue(refused("{\"format\": 1, \"origin\": [1, 2]}").contains("origin 应当是 [x, y, z]"));
        assertTrue(refused("{\"format\": 1, \"origin\": [1, 2, 3.5]}").contains("origin 应当是整数"));
        assertTrue(refused("{\"format\": 1, \"update_shapes\": 1}").contains("update_shapes 应当是 true 或 false"));
        assertTrue(refused("{\"format\": 1, \"markers\": {}}").contains("markers 应当是数组"));
        var many = new StringBuilder("{\"format\": 1, \"markers\": [");
        for (int i = 0; i <= BuildManifest.MAX_MARKERS; i++) many.append(i == 0 ? "" : ",").append("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0, 0]}");
        assertTrue(refused(many + "]}").contains("最多 512"));
        var signs = new StringBuilder("{\"format\": 1, \"signs\": [");
        for (int i = 0; i <= BuildManifest.MAX_SIGNS; i++) signs.append(i == 0 ? "" : ",").append("{\"at\": [0, 0, 0]}");
        assertTrue(refused(signs + "]}").contains("最多 256"));
    }

    @Test void assemblySeatsParseAndOtherFunctionsRefuseThem() throws PackException {
        var seat = parse(marker("{\"function\": \"assembly\", \"as\": \"seat\", \"at\": [4, 2, 6]}")).markers().get(1);
        assertEquals(dev.rushorrot.core.lobby.plan.Binding.SEAT, seat.spec().binding());
        assertEquals(new dev.rushorrot.core.lobby.plan.Cell(4, 2, 6), seat.at());
        assertTrue(refused(marker("{\"function\": \"rules\", \"as\": \"seat\", \"at\": [0, 0, 0]}")).contains("不能绑定为席位"));
        // Issue #161: a bed of rebirth.
        var altar = parse(marker("{\"function\": \"altar_pad\", \"as\": \"seat\", \"at\": [8, 2, 6]}")).markers().get(1);
        assertEquals(dev.rushorrot.core.lobby.plan.LobbyFunction.ALTAR_PAD, altar.spec().function());
        assertEquals(dev.rushorrot.core.lobby.plan.Binding.SEAT, altar.spec().binding());
    }

    /** Design 4.6: an archive stand may carry its rank; the marker placed from it reads back the same. */
    @Test void archiveStandsTakeARank() throws PackException {
        var stand = parse(marker("{\"function\": \"archive_slot\", \"as\": \"point\", \"at\": [4, 2, 6], \"yaw\": 180, \"rank\": 2}")).markers().get(1);
        assertEquals(MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, dev.rushorrot.core.lobby.plan.Binding.POINT).withRank(2), stand.spec());
        assertEquals(new MarkerTags.Ok(stand.spec()), MarkerTags.parseMarker(MarkerTags.format(stand.spec())));
        var auto = parse(marker("{\"function\": \"archive_slot\", \"as\": \"point\", \"at\": [4, 2, 6]}")).markers().get(1);
        assertEquals(0, auto.spec().rank());
    }

    /** Design 自定义假人 6.4: person stands may carry their style, a custom figure who it shows. */
    @Test void personStandsTakeTheirSettings() throws PackException {
        var figure = parse(marker("""
                {"function": "figure_slot", "as": "point", "at": [4, 2, 6], "account": "LeifWebber", "name": "小叶", "detail": "服主",
                 "look": "head", "hittable": false, "pose": "crouching"}""")).markers().get(1);
        assertEquals(LobbyFunction.FIGURE_SLOT, figure.spec().function());
        assertEquals(dev.rushorrot.core.lobby.plan.StandStyle.DEFAULT.withLook(dev.rushorrot.core.lobby.plan.StandLook.HEAD).withHittable(false)
                .withPose(dev.rushorrot.core.lobby.plan.StandPose.CROUCHING), figure.style());
        assertEquals(new dev.rushorrot.core.lobby.plan.Credit("小叶", "LeifWebber", null, null), figure.who());
        assertEquals("服主", figure.detail());
        var author = parse(marker("{\"function\": \"author_slot\", \"as\": \"point\", \"at\": [4, 2, 6], \"pose\": \"sleeping\"}")).markers().get(1);
        assertEquals(dev.rushorrot.core.lobby.plan.StandPose.SLEEPING, author.style().pose());
        assertNull(author.who());
        var bare = parse(marker("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [4, 2, 6]}")).markers().get(1);
        assertFalse(bare.configured());
        var nameOnly = parse(marker("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [4, 2, 6], \"name\": \"路人\"}")).markers().get(1);
        assertEquals(new dev.rushorrot.core.lobby.plan.Credit("路人", null, null, null), nameOnly.who());
    }

    @Test void markerRefusalsNameTheEntryAndItsFunction() {
        // Each refusal: the second entry, with what is wrong.
        var cases = List.of(
                List.of("1", "应当是 JSON 对象"),
                List.of("{\"as\": \"click\", \"at\": [0, 0, 0]}", "缺少 function"),
                List.of("{\"function\": \"lectern\", \"as\": \"click\", \"at\": [0, 0, 0]}", "未知功能 lectern"),
                List.of("{\"function\": \"rules\", \"at\": [0, 0, 0]}", "缺少 as"),
                List.of("{\"function\": \"rules\", \"as\": \"button\", \"at\": [0, 0, 0]}", "未知的 as：button"),
                List.of("{\"function\": \"landing_central\", \"as\": \"zone\", \"shape\": \"box\", \"box\": [1, 1, 1], \"at\": [0, 0, 0]}", "不能绑定为区域"),
                List.of("{\"function\": \"rules\", \"as\": \"click\"}", "缺少 at"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0]}", "at 应当是 [x, y, z]"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0.5, 0]}", "at 应当是整数"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, \"0\", 0]}", "at 应当是整数"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 3000000000, 0]}", "at 应当是整数"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0, 0], \"yaw\": \"north\"}", "yaw 应当是数字"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0, 0], \"shape\": \"flood\"}", "只有区域（zone）标记才能带"),
                List.of("{\"function\": \"rules\", \"as\": \"click\", \"at\": [0, 0, 0], \"materials\": []}", "只有区域（zone）标记才能带"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"at\": [0, 0, 0]}", "区域标记需要 shape"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"ring\", \"at\": [0, 0, 0]}", "未知的 shape：ring"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"flood\", \"box\": [1, 1, 1], \"at\": [0, 0, 0]}", "连片区域（flood）不能带 box"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"flood\", \"materials\": \"minecraft:stone\", \"at\": [0, 0, 0]}", "materials 应当是数组"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"flood\", \"materials\": [\"Lime_Wool\"], \"at\": [0, 0, 0]}", "不是方块 id"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"flood\", \"materials\": [\"minecraft:lime_wol\"], \"at\": [0, 0, 0]}", "不是已知的方块"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"materials\": [\"minecraft:oak_slabb\"], \"box\": [1, 1, 1], \"at\": [0, 0, 0]}", "不是已知的方块"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"at\": [0, 0, 0]}", "方框区域需要 box"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"box\": [1, 1], \"at\": [0, 0, 0]}", "box 应当是 [宽, 高, 深]"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"box\": [1, 65, 1], \"at\": [0, 0, 0]}", "0–64"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"box\", \"box\": [1, -1, 1], \"at\": [0, 0, 0]}", "0–64"),
                List.of("{\"function\": \"podium\", \"as\": \"point\", \"at\": [0, 0, 0], \"rank\": 1}", "只有档案展位（archive_slot）才能带 rank"),
                List.of("{\"function\": \"assembly\", \"as\": \"zone\", \"shape\": \"flood\", \"at\": [0, 0, 0], \"rank\": 1}", "只有档案展位（archive_slot）才能带 rank"),
                List.of("{\"function\": \"archive_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"rank\": 6}", "rank 应当是 1–5 的整数"),
                List.of("{\"function\": \"archive_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"rank\": 0}", "rank 应当是 1–5 的整数"),
                List.of("{\"function\": \"archive_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"rank\": \"1\"}", "rank 应当是 1–5 的整数"),
                List.of("{\"function\": \"mod_author_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"look\": \"head\"}", "才能带 look、hittable、pose"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"look\": \"spin\"}", "look 应当是 still、head、body 之一：spin"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"pose\": \"fall_flying\"}", "pose 应当是 standing、crouching、swimming、gliding、sleeping 之一"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"hittable\": \"no\"}", "hittable 应当是 true 或 false"),
                List.of("{\"function\": \"author_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"account\": \"x\"}", "只有自定义假人（figure_slot）才能带 account、name、detail"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"account\": \"a b\"}", "account 应当是最多 16 个字符"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"detail\": \"%s\"}".formatted("说".repeat(33)), "说明行最多 32 个字"),
                List.of("{\"function\": \"figure_slot\", \"as\": \"point\", \"at\": [0, 0, 0], \"name\": 3}", "name 应当是字符串"));
        for (var c : cases) {
            var message = refused(marker(c.get(0)));
            assertTrue(message.startsWith("建筑清单 camp.ror.json 有误：第 2 条标记"), message);
            assertTrue(message.contains(c.get(1)), c.get(0) + " → " + message);
        }
        assertTrue(refused(marker("{\"function\": \"landing_central\", \"as\": \"click\", \"at\": [0, 0, 0]}"))
                .contains("第 2 条标记（【中央落点】）：不能绑定为点击（click），可用：点（point）"));
    }

    @Test void signRefusals() {
        var cases = List.of(
                List.of("[]", "应当是 JSON 对象"),
                List.of("{\"front\": []}", "缺少 at"),
                List.of("{\"at\": [0, 0]}", "at 应当是 [x, y, z]"),
                List.of("{\"at\": [0, 0, 0], \"front\": \"hello\"}", "front 应当是数组"),
                List.of("{\"at\": [0, 0, 0], \"front\": [\"1\", \"2\", \"3\", \"4\", \"5\"]}", "front 有 5 项，最多 4 项"),
                List.of("{\"at\": [0, 0, 0], \"back\": [1]}", "back 的每一行 应当是字符串"),
                List.of("{\"at\": [0, 0, 0], \"front\": [\"" + "x".repeat(65) + "\"]}", "front 第 1 行超过 64 个字符"));
        for (var c : cases) {
            var message = refused(sign(c.get(0)));
            assertTrue(message.startsWith("建筑清单 camp.ror.json 有误：第 1 条告示牌："), message);
            assertTrue(message.contains(c.get(1)), c.get(0) + " → " + message);
        }
    }
}
