package dev.rushorrot.lobby.pack;

import static dev.rushorrot.lobby.pack.PackFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.record.ItemLooks;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Design 自定义假人 6.1 and 7: person stand settings in pack.json, on markers, and through the pack's cleaning. */
final class PersonStandDataTest {
    private static RegistryAccess registries;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    private static final Point FIGURE = new Point(-10.5, 64, 10.5, 90), BARE = new Point(-12.5, 64, 10.5, 90);
    private static final Point AUTHOR = new Point(-8.5, 64, 10.5, 90);
    private static final PersonPage PAGE = new PersonPage("感谢游玩\n第二行", List.of(PageButton.url("个人网站", "https://oksanye.com"),
            PageButton.copy("复制群号", "123456")));

    /**
     * An item text as {@link ItemLooks#encode} writes one; opaque to pack.json. Unit tests cannot build an item stack
     * (item components are bound only once a server loads its data), so converting gear is left to game tests.
     */
    private static String helmet() { return "{\"id\":\"minecraft:diamond_helmet\",\"count\":1}"; }

    private static LobbyPlan personPlan() {
        var base = plan();
        var points = new EnumMap<>(base.points());
        points.put(LobbyFunction.FIGURE_SLOT, List.of(FIGURE, BARE));
        points.put(LobbyFunction.AUTHOR_SLOT, List.of(AUTHOR));
        var gear = new ArrayList<String>(StandStyle.NO_GEAR);
        gear.set(StandStyle.HEAD, helmet());
        var styles = Map.of(FIGURE, StandStyle.DEFAULT.withLook(StandLook.HEAD).withHittable(false).withPose(StandPose.SLEEPING).withGear(gear),
                AUTHOR, StandStyle.DEFAULT.withLook(StandLook.STILL));
        var who = new Credit("小叶", "LeifWebber", new UUID(1, 2), new PlayerSkin("dGV4", "c2ln"), PAGE);
        return new LobbyPlan(base.bounds(), base.triggers(), base.models(), points, base.zones(), base.altarLights(), base.texts(),
                base.seats(), Map.of(), styles, List.of(new Figure(FIGURE, who, "服主")));
    }

    // ---- pack.json ----

    @Test void stylesAndFiguresRoundTripAndAreLeftOutWhenNone() throws PackException {
        var plan = personPlan();
        var text = LobbyPlanJson.write(LobbyPlanJson.planToJson(plan));
        var read = LobbyPlanJson.planFromJson(LobbyPlanJson.parse(text), BOUNDS);
        assertEquals(plan, read);
        assertEquals(text, LobbyPlanJson.write(LobbyPlanJson.planToJson(read)), "stable");
        assertTrue(text.contains("\"pose\": \"sleeping\""), text);
        assertTrue(text.contains("\"url\": \"https://oksanye.com\""), text);
        var bare = LobbyPlanJson.planToJson(plan());
        assertFalse(bare.has("stand_styles"));
        assertFalse(bare.has("figures"));
        var figure = LobbyPlanJson.planToJson(plan).getAsJsonArray("figures").get(0).getAsJsonObject();
        assertEquals(List.of("point", "name", "account", "uuid", "skin", "page", "detail"), List.copyOf(figure.keySet()));
        var style = LobbyPlanJson.planToJson(plan).getAsJsonArray("stand_styles");
        assertEquals(2, style.size());
        assertFalse(style.get(0).getAsJsonObject().has("gear"), "no gear, no key; the authors' stands come first");
        assertTrue(style.get(1).getAsJsonObject().has("gear"));
    }

    @Test void creditPagesRoundTripAndAreLeftOutWhenEmpty() throws PackException {
        var credits = new PackCredits(List.of(new Credit("小叶", "LeifWebber", null, null, PAGE)), List.of(Credit.named("Bea")));
        var json = new JsonObject();
        LobbyPlanJson.creditsToJson(credits, json);
        assertEquals(credits, LobbyPlanJson.creditsFromJson(LobbyPlanJson.parse(LobbyPlanJson.write(json))));
        assertFalse(json.getAsJsonArray("coauthors").get(0).getAsJsonObject().has("page"));
    }

    @Test void aStrangersPersonDataIsCleanedNotRefused() throws PackException {
        var json = LobbyPlanJson.planToJson(personPlan());
        var styles = json.getAsJsonArray("stand_styles");
        var first = styles.get(1).getAsJsonObject();
        first.addProperty("look", "spin");
        first.addProperty("hittable", "yes");
        first.add("gear", JsonParser.parseString("[\"not json\", \"" + "x".repeat(10) + "\", {\"id\": 1}, \"{\\\"id\\\":\\\"minecraft:stone\\\"}\", null, null]"));
        var deep = "{\"id\":\"minecraft:stone\",\"x\":" + "[".repeat(LobbyPlanJson.MAX_GEAR_NESTING) + "]".repeat(LobbyPlanJson.MAX_GEAR_NESTING) + "}";
        var deepGear = first.getAsJsonArray("gear");
        deepGear.set(4, new com.google.gson.JsonPrimitive(deep));
        // Brackets inside a string are no nesting.
        var bracketed = "{\"id\":\"minecraft:stone\",\"x\":\"" + "[{".repeat(100) + "\\\"\"}";
        deepGear.set(5, new com.google.gson.JsonPrimitive(bracketed));
        styles.add(JsonParser.parseString("{\"point\": [99.5, 64, 99.5, 0], \"look\": \"head\"}"));
        styles.add(JsonParser.parseString("{\"point\": [1, 2], \"look\": \"head\"}"));
        styles.add(JsonParser.parseString("3"));
        var figures = json.getAsJsonArray("figures");
        var figure = figures.get(0).getAsJsonObject();
        figure.addProperty("name", "名".repeat(40));
        figure.addProperty("account", "a b");
        figure.addProperty("uuid", "1-2-3-4-5");
        figure.addProperty("detail", "说\u0007明");
        figure.add("page", JsonParser.parseString("""
                {"text": "%s", "buttons": [{"label": "坏", "url": "http://x.y"}, {"label": "好", "url": "https://a.b"}, {"label": "无"},
                  {"label": "1", "copy": "1"}, {"label": "2", "copy": "2"}, {"label": "3", "copy": "3"}, {"label": "4", "copy": "4"}]}
                """.formatted("字".repeat(600))));
        figures.add(JsonParser.parseString("{\"point\": [-10.5, 64, 10.5, 90], \"name\": \"同一个点的第二个\"}"));
        figures.add(JsonParser.parseString("{\"point\": [0.5, 64, 0.5, 0], \"name\": \"不是假人展位\"}"));
        var read = LobbyPlanJson.planFromJson(json, BOUNDS);

        var style = read.style(FIGURE);
        assertEquals(StandLook.BODY, style.look(), "an unknown look is the default");
        assertTrue(style.hittable(), "a hittable that is no boolean is the default");
        assertEquals(StandPose.SLEEPING, style.pose());
        assertEquals(java.util.Arrays.asList(null, null, null, "{\"id\":\"minecraft:stone\"}", null, bracketed), style.gear(),
                "only items' JSON stays, nested no deeper than the cap");
        assertNull(LobbyPlanJson.strictJson(deep, LobbyPlanJson.MAX_GEAR_NESTING), "one level too deep");
        var deepest = "{\"id\":\"minecraft:stone\",\"x\":" + "[".repeat(LobbyPlanJson.MAX_GEAR_NESTING - 1) + "]".repeat(LobbyPlanJson.MAX_GEAR_NESTING - 1) + "}";
        assertNotNull(LobbyPlanJson.strictJson(deepest, LobbyPlanJson.MAX_GEAR_NESTING), "as deep as the cap allows");
        // What only a lenient reading takes is no item's JSON: a comment could otherwise hide a quote from a count of the depth.
        assertNull(LobbyPlanJson.strictJson("{\"id\":\"minecraft:stone\",/*\"*/\"x\":" + "[".repeat(100) + "]".repeat(100) + "}", LobbyPlanJson.MAX_GEAR_NESTING));
        assertNull(LobbyPlanJson.strictJson("{\"id\":\"minecraft:stone\"/* a comment */}", LobbyPlanJson.MAX_GEAR_NESTING));
        assertNull(LobbyPlanJson.strictJson("{id:stone}", LobbyPlanJson.MAX_GEAR_NESTING), "unquoted");
        assertNull(LobbyPlanJson.strictJson("{\"id\":\"minecraft:stone\"} {}", LobbyPlanJson.MAX_GEAR_NESTING), "more than one value");
        assertEquals(2, read.standStyles().size(), "entries for no stand go");

        assertEquals(1, read.figures().size());
        var who = read.figure(FIGURE).orElseThrow().who();
        assertEquals("名".repeat(32), who.name());
        assertNull(who.account());
        assertNull(who.id());
        assertEquals("说明", read.figure(FIGURE).orElseThrow().detail());
        assertEquals(500, who.page().text().length());
        assertEquals(List.of("好", "1", "2", "3"), who.page().buttons().stream().map(PageButton::label).toList());
        assertEquals(List.of(), read.figures().getFirst().problems());
        assertEquals(List.of(), who.page().problems());
    }

    @Test void aWronglyShapedSectionIsABrokenPack() {
        var json = LobbyPlanJson.planToJson(plan());
        json.addProperty("figures", "nobody");
        assertThrows(PackException.class, () -> LobbyPlanJson.planFromJson(json, BOUNDS));
    }

    // ---- marker data ----

    @Test void standDataRoundTripsThroughItsTag() {
        var data = new StandData(StandStyle.DEFAULT.withPose(StandPose.CROUCHING).withHittable(false),
                new Credit("小叶", "LeifWebber", new UUID(1, 2), null, PAGE), "服主");
        var tag = data.toTag(registries);
        assertEquals("crouching", tag.getStringOr("pose", ""));
        assertFalse(tag.contains("gear"), "no gear, no key");
        assertEquals("00000000-0000-0001-0000-000000000002", tag.getStringOr("uuid", ""));
        assertEquals(data, StandData.fromTag(tag, registries));
        var entity = new CompoundTag();
        var custom = new CompoundTag();
        custom.put(StandData.KEY, tag);
        entity.put("data", custom);
        assertEquals(data, StandData.fromEntityNbt(entity, registries));
        assertEquals(data.figure(FIGURE), new Figure(FIGURE, data.who(), "服主"));
        assertEquals(StandData.NONE, StandData.fromEntityNbt(new CompoundTag(), registries));
        assertTrue(StandData.NONE.toTag(registries).isEmpty());
        assertTrue(StandData.NONE.isEmpty());
        assertFalse(StandData.NONE.givesSomebody());
        assertTrue(StandData.NONE.withDetail("x").givesSomebody());
        var changed = data.withStyle(data.style().withLook(StandLook.STILL));
        assertEquals(StandLook.STILL, StandData.fromTag(changed.toTag(registries), registries).style().look(), "read, change one thing, write");
    }

    @Test void standDataIsReadLeniently() {
        var tag = new CompoundTag();
        tag.putString("look", "spin");
        tag.putString("hittable", "no");
        tag.putString("pose", "sleeping");
        tag.putString("uuid", "not-a-uuid");
        tag.putString("account", "a b");
        tag.putString("name", "名".repeat(40));
        tag.putInt("detail", 3);
        tag.putString("unknown", "ignored");
        var gear = new ListTag();
        gear.add(StringTag.valueOf("not an item"));
        var bogus = new CompoundTag(); bogus.putString("id", "minecraft:no_such_item");
        gear.add(bogus);
        tag.put("gear", gear);
        var page = new CompoundTag();
        page.putString("text", "a\u0000b");
        var buttons = new ListTag();
        var http = new CompoundTag(); http.putString("label", "坏"); http.putString("url", "http://x.y");
        var copy = new CompoundTag(); copy.putString("label", "群"); copy.putString("copy", "1");
        buttons.add(http); buttons.add(copy); buttons.add(StringTag.valueOf("x"));
        page.put("buttons", buttons);
        tag.put("page", page);
        var data = StandData.fromTag(tag, registries);
        assertEquals(StandStyle.DEFAULT.withPose(StandPose.SLEEPING), data.style());
        assertNull(data.who().id());
        assertNull(data.who().account());
        assertEquals("名".repeat(32), data.who().name());
        assertEquals("", data.detail());
        assertEquals(new PersonPage("ab", List.of(PageButton.copy("群", "1"))), data.who().page());
    }

    // ---- the pack's cleaning ----

    @Test void aMarkersStandDataSurvivesDraftCleaningOnlyAsDefined() {
        var tile = tile();
        var stand = new CompoundTag();
        stand.putString("id", "minecraft:armor_stand");
        var tags = new ListTag();
        tags.add(StringTag.valueOf(MarkerTags.MARKER));
        tags.add(StringTag.valueOf(MarkerTags.FUNCTION + LobbyFunction.FIGURE_SLOT.id()));
        stand.put("Tags", tags);
        var data = new CompoundTag();
        data.putString("other_mod", "dropped");
        var ror = new CompoundTag();
        ror.putString("pose", "gliding");
        ror.putString("name", "小叶");
        ror.putString("smuggled", "dropped");
        var gear = new ListTag();
        var item = new CompoundTag();
        item.putString("id", "minecraft:diamond_sword");
        item.putInt("count", 1);
        var components = new CompoundTag();
        components.putInt("minecraft:repair_cost", 3);
        components.putBoolean("minecraft:enchantment_glint_override", true);
        item.put("components", components);
        gear.add(new CompoundTag());
        gear.add(item);
        ror.put("gear", gear);
        data.put(StandData.KEY, ror);
        stand.put("data", data);
        var plain = new CompoundTag();
        plain.putString("id", "minecraft:armor_stand");
        plain.put("data", data.copy());
        var entities = new ListTag();
        entities.add(entity(stand));
        entities.add(entity(plain));
        tile.put("entities", entities);

        var draft = tile.copy();
        TileSanitizer.sanitize(draft, SanitizeMode.DRAFT);
        var kept = draft.getListOrEmpty("entities").getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").getCompoundOrEmpty("data");
        assertEquals(java.util.Set.of(StandData.KEY), kept.keySet(), "only the stand data stays");
        var clean = kept.getCompoundOrEmpty(StandData.KEY);
        assertFalse(clean.contains("smuggled"));
        assertEquals("gliding", clean.getStringOr("pose", ""));
        assertEquals("小叶", clean.getStringOr("name", ""));
        var sword = clean.getListOrEmpty("gear").getCompoundOrEmpty(1);
        assertEquals("minecraft:diamond_sword", sword.getStringOr("id", ""));
        assertFalse(sword.getCompoundOrEmpty("components").contains("minecraft:repair_cost"), "the item is cleaned as equipment is");
        assertTrue(sword.getCompoundOrEmpty("components").contains("minecraft:enchantment_glint_override"));
        assertFalse(draft.getListOrEmpty("entities").getCompoundOrEmpty(1).getCompoundOrEmpty("nbt").contains("data"),
                "another entity's data goes, as before");

        var install = tile.copy();
        TileSanitizer.sanitize(install, SanitizeMode.INSTALL);
        assertEquals(1, install.getListOrEmpty("entities").size(), "installing drops markers whole");
        assertFalse(install.getListOrEmpty("entities").getCompoundOrEmpty(0).getCompoundOrEmpty("nbt").contains("data"));
    }

    private static CompoundTag entity(CompoundTag nbt) {
        var entry = new CompoundTag();
        entry.put("pos", doubles(1.5, 1, 1.5));
        entry.put("blockPos", ints(1, 1, 1));
        var withPos = nbt.copy();
        withPos.put("Pos", doubles(1.5, 1, 1.5));
        entry.put("nbt", withPos);
        return entry;
    }

    private static ListTag doubles(double... values) {
        var list = new ListTag();
        for (var v : values) list.add(net.minecraft.nbt.DoubleTag.valueOf(v));
        return list;
    }
}
