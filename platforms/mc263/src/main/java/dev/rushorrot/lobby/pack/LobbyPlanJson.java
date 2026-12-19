package dev.rushorrot.lobby.pack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.core.round.PlayerSkin;
import java.io.IOException;
import java.io.StringReader;
import java.util.*;

/**
 * {@code pack.json} and its {@code plan} field, and the installed lobby's {@code current.json}. Output is stable (fixed key order, sorted floor cells) and indented
 * two spaces with number arrays kept on one line, so a pack committed to the repository diffs well. Reading caps
 * every array so a hostile file cannot make us allocate much more than its own size.
 */
public final class LobbyPlanJson {
    /** Cells in one floor zone. */
    static final int MAX_CELLS = 4096 * 4;
    /** Entries in any other list: triggers, models, points, zones, lights, texts, seats, authors and co-authors. */
    static final int MAX_ITEMS = 4096;
    private static final int MAX_STRING = 256;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private LobbyPlanJson() {}

    // ---- pack.json ----

    public static JsonObject packToJson(PackManifest manifest, LobbyPlan plan) { return packToJson(manifest, plan, null); }

    /** {@code environment} null leaves the field out: such a pack installs with {@link PackEnvironment#DEFAULT}. */
    public static JsonObject packToJson(PackManifest manifest, LobbyPlan plan, PackEnvironment environment) {
        if (!plan.bounds().equals(manifest.bounds())) throw new IllegalArgumentException("plan and manifest bounds differ");
        var json = new JsonObject();
        json.addProperty("format", manifest.format());
        json.addProperty("id", manifest.id());
        json.addProperty("name", manifest.name());
        creditsToJson(manifest.credits(), json);
        json.addProperty("version", manifest.version());
        json.addProperty("created", manifest.created());
        json.addProperty("mod_version", manifest.modVersion());
        json.addProperty("data_version", manifest.dataVersion());
        json.add("bounds", box(manifest.bounds()));
        lookToJson(manifest.look(), json);
        if (environment != null) json.add("environment", environmentToJson(environment));
        json.add("plan", planToJson(plan));
        return json;
    }

    static JsonObject environmentToJson(PackEnvironment environment) {
        var json = new JsonObject();
        json.addProperty("time", environment.time());
        json.addProperty("day_cycle", environment.dayCycle());
        json.addProperty("weather", environment.weather().id);
        json.addProperty("weather_cycle", environment.weatherCycle());
        return json;
    }

    /**
     * The time and weather of {@code pack.json} (issue 146). A pack without the field, or without one of its keys, has
     * {@link PackEnvironment#DEFAULT}'s there: packs from before lobbies carried an environment install as they did.
     */
    public static PackEnvironment environmentFromPack(JsonObject json) throws PackException {
        if (!json.has("environment")) return PackEnvironment.DEFAULT;
        try {
            var o = object(json.get("environment"), "environment");
            var standard = PackEnvironment.DEFAULT;
            int time = o.has("time") ? integer(o.get("time"), "environment.time") : standard.time();
            if (time < 0 || time >= PackEnvironment.TIME_PERIOD) throw new Malformed("environment.time 必须在 0 到 " + (PackEnvironment.TIME_PERIOD - 1) + " 之间");
            var weather = standard.weather();
            if (o.has("weather")) {
                var id = string(o.get("weather"), "environment.weather");
                weather = PackEnvironment.Weather.byId(id).orElseThrow(() -> new Malformed("未知天气 " + id));
            }
            return new PackEnvironment(time, o.has("day_cycle") ? bool(o.get("day_cycle"), "environment.day_cycle") : standard.dayCycle(),
                    weather, o.has("weather_cycle") ? bool(o.get("weather_cycle"), "environment.weather_cycle") : standard.weatherCycle());
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
    }

    /**
     * Writes {@code look} into {@code json} as {@code icon: {item, glint}} and {@code description}; a part that is
     * unset is left out, so a pack without a look reads exactly as packs did before it had one.
     */
    public static void lookToJson(PackLook look, JsonObject json) {
        if (look.icon() != null || look.glint()) {
            var icon = new JsonObject();
            if (look.icon() != null) icon.addProperty("item", look.icon());
            icon.addProperty("glint", look.glint());
            json.add("icon", icon);
        }
        if (look.description() != null) json.addProperty("description", look.description());
    }

    /**
     * The {@code icon} and {@code description} of {@code json}: a {@code pack.json}, an installation's {@code pack}
     * or a pack source's {@code lobby.json}. Missing parts are unset. {@link PackLook#problems} is the caller's to check.
     */
    public static PackLook lookFromJson(JsonObject json) throws PackException {
        try {
            String item = null;
            boolean glint = false;
            if (json.has("icon") && !json.get("icon").isJsonNull()) {
                var icon = object(json.get("icon"), "icon");
                item = optionalString(icon, "item");
                glint = icon.has("glint") && bool(icon.get("glint"), "icon.glint");
            }
            return new PackLook(item, glint, description(json));
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
    }

    /** The header only; callers check {@link PackManifest#problems} before reading the plan. */
    public static PackManifest manifestFromJson(JsonObject json) throws PackException {
        try {
            return new PackManifest(json.has("format") ? integer(json.get("format"), "format") : 0,
                    optionalString(json, "id"), optionalString(json, "name"), credits(json),
                    json.has("version") ? integer(json.get("version"), "version") : 0,
                    optionalString(json, "created"), optionalString(json, "mod_version"),
                    json.has("data_version") ? integer(json.get("data_version"), "data_version") : 0,
                    json.has("bounds") ? box(json.get("bounds"), "bounds") : null, lookFromJson(json));
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
    }

    // ---- credits ----

    /**
     * Writes {@code credits} into {@code json} as {@code authors} and, when there are any, {@code coauthors}: each
     * credit an object of {@code name} and, when known, {@code account}, {@code uuid} and {@code skin}.
     */
    public static void creditsToJson(PackCredits credits, JsonObject json) {
        json.add("authors", creditsToJson(credits.authors()));
        if (!credits.coauthors().isEmpty()) json.add("coauthors", creditsToJson(credits.coauthors()));
    }

    private static JsonArray creditsToJson(List<Credit> credits) {
        var array = new JsonArray();
        for (var credit : credits) {
            var o = new JsonObject();
            o.addProperty("name", credit.name());
            identityToJson(credit, o);
            array.add(o);
        }
        return array;
    }

    /** A credit's {@code account}, {@code uuid}, {@code skin} and {@code page}, each only when it has one. */
    private static void identityToJson(Credit credit, JsonObject o) {
        if (credit.account() != null) o.addProperty("account", credit.account());
        if (credit.id() != null) o.addProperty("uuid", credit.id().toString());
        if (credit.skin() != null) {
            var skin = new JsonObject();
            skin.addProperty("value", credit.skin().value());
            if (credit.skin().signature() != null) skin.addProperty("signature", credit.skin().signature());
            o.add("skin", skin);
        }
        if (!credit.page().isEmpty()) o.add("page", pageToJson(credit.page()));
    }

    /** {@code {text, buttons: [{label, url} | {label, copy}]}}; an empty text or no buttons is left out. */
    static JsonObject pageToJson(PersonPage page) {
        var o = new JsonObject();
        if (!page.text().isEmpty()) o.addProperty("text", page.text());
        if (!page.buttons().isEmpty()) {
            var buttons = new JsonArray();
            for (var button : page.buttons()) {
                var b = new JsonObject();
                b.addProperty("label", button.label());
                b.addProperty(button.kind().id, button.value());
                buttons.add(b);
            }
            o.add("buttons", buttons);
        }
        return o;
    }

    /**
     * A {@code page} as {@link #pageToJson} writes it, {@link PersonPage#sanitized}: whoever wrote it, what breaks a
     * rule goes rather than the whole pack. Anything not an object is no page.
     */
    static PersonPage page(JsonElement element) {
        if (element == null || !element.isJsonObject()) return PersonPage.EMPTY;
        var o = element.getAsJsonObject();
        var text = looseString(o.get("text"));
        var buttons = new ArrayList<PageButton>();
        if (o.get("buttons") instanceof JsonArray array)
            for (var e : array.asList().subList(0, Math.min(array.size(), MAX_ITEMS))) {
                if (!e.isJsonObject()) continue;
                var b = e.getAsJsonObject();
                var label = looseString(b.get("label"));
                var url = looseString(b.get(PageButton.Kind.URL.id));
                var copy = looseString(b.get(PageButton.Kind.COPY.id));
                if (url != null) buttons.add(PageButton.url(label, url));
                else if (copy != null) buttons.add(PageButton.copy(label, copy));
            }
        return new PersonPage(text, buttons).sanitized();
    }

    /** A string of any length, or null when {@code element} is none; for fields that are cut to size, not refused. */
    private static String looseString(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString() ? element.getAsString() : null;
    }

    /**
     * The {@code authors} and {@code coauthors} of {@code json}: a {@code pack.json}, an installation's {@code pack},
     * a draft's credits or a pack source's {@code lobby.json}. Either may be missing (nobody). An element may be a
     * string, a name that is also the account ({@link Credit#named}): how packs credited people before co-authors, and
     * how {@code lobby.json} may. A stranger's pack is not refused for a broken {@code uuid} or {@code skin}: they are
     * dropped. {@link PackManifest#problems} is the caller's to check.
     */
    public static PackCredits creditsFromJson(JsonObject json) throws PackException {
        try {
            return credits(json);
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
    }

    private static PackCredits credits(JsonObject json) throws Malformed {
        return new PackCredits(credits(json, "authors"), credits(json, "coauthors"));
    }

    private static List<Credit> credits(JsonObject json, String key) throws Malformed {
        if (!json.has(key) || json.get(key).isJsonNull()) return List.of();
        var out = new ArrayList<Credit>();
        for (var element : array(json.get(key), key, MAX_ITEMS)) {
            if (element.isJsonPrimitive()) { out.add(Credit.named(string(element, key))); continue; }
            var o = object(element, key);
            out.add(new Credit(string(o.get("name"), key + ".name"), optionalString(o, "account"), uuid(o.get("uuid")), skin(o.get("skin")),
                    page(o.get("page"))));
        }
        return out;
    }

    /**
     * A credit's {@code uuid}; null when absent or not one. Only the canonical form counts (any case): {@code
     * UUID.fromString} also takes short groups such as {@code 1-2-3-4-5}, which a stranger's pack could use to name
     * someone it does not mean to.
     */
    private static UUID uuid(JsonElement element) {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) return null;
        return uuid(element.getAsString());
    }

    /** {@code text} as a UUID in its canonical form (any case), else null; also how marker data reads one ({@link StandData}). */
    static UUID uuid(String text) {
        if (text == null) return null;
        try {
            var id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? id : null;
        } catch (IllegalArgumentException broken) {
            return null;
        }
    }

    /**
     * A credit's {@code skin}: {@code {value, signature}}, the signature optional; null when absent or unusable, as
     * {@link PlayerSkin} judges it (its length limits among others), or when no client could be sent it
     * ({@link dev.rushorrot.record.PlayerSkins#sendable}).
     */
    private static PlayerSkin skin(JsonElement element) {
        if (element == null || !element.isJsonObject()) return null;
        var o = element.getAsJsonObject();
        var value = o.get("value");
        var signature = o.get("signature");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        boolean signed = signature != null && !signature.isJsonNull();
        if (signed && (!signature.isJsonPrimitive() || !signature.getAsJsonPrimitive().isString())) return null;
        try {
            // A skin no client could be sent is as good as none: every statue and head of it would fail its packet.
            return dev.rushorrot.record.PlayerSkins.sendable(new PlayerSkin(value.getAsString(), signed ? signature.getAsString() : null));
        } catch (IllegalArgumentException unusable) {
            return null;
        }
    }

    /**
     * The optional {@code description}; absent or null is none. Its own cap is wider than {@link #MAX_STRING}: anything this
     * reads is still within twice {@link PackLook#MAX_DESCRIPTION} chars, and {@link PackLook#problems} judges the code points.
     */
    private static String description(JsonObject json) throws Malformed {
        if (!json.has("description") || json.get("description").isJsonNull()) return null;
        var element = json.get("description");
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw new Malformed("description 应当是字符串");
        var s = element.getAsString();
        if (s.length() > 2 * PackLook.MAX_DESCRIPTION) throw new Malformed("description 太长");
        return s;
    }

    /** The plan of an already accepted manifest; {@code bounds} lives in the header, not in {@code plan}. */
    public static LobbyPlan planFromPack(JsonObject json, Box bounds) throws PackException {
        if (!json.has("plan") || !json.get("plan").isJsonObject()) throw new PackException("pack.json 缺少 plan");
        return planFromJson(json.getAsJsonObject("plan"), bounds);
    }

    // ---- current.json ----

    public static JsonObject installationToJson(LobbyInstallation installation) {
        var json = new JsonObject();
        json.addProperty("seq", installation.seq());
        json.addProperty("dimension", installation.dimension());
        var pack = new JsonObject();
        pack.addProperty("id", installation.pack().id());
        pack.addProperty("name", installation.pack().name());
        pack.addProperty("version", installation.pack().version());
        creditsToJson(installation.pack().credits(), pack);
        pack.addProperty("sha256", installation.pack().sha256());
        lookToJson(installation.pack().look(), pack);
        json.add("pack", pack);
        json.add("bounds", box(installation.plan().bounds()));
        json.add("plan", planToJson(installation.plan()));
        json.addProperty("state", installation.state().name());
        return json;
    }

    public static LobbyInstallation installationFromJson(JsonObject json) throws PackException {
        LobbyInstallation.Pack pack;
        Box bounds;
        int seq;
        String dimension;
        LobbyInstallation.State state;
        try {
            seq = integer(json.get("seq"), "seq");
            dimension = string(json.get("dimension"), "dimension");
            var p = object(json.get("pack"), "pack");
            pack = new LobbyInstallation.Pack(string(p.get("id"), "pack.id"), string(p.get("name"), "pack.name"),
                    integer(p.get("version"), "pack.version"), credits(p), string(p.get("sha256"), "pack.sha256"),
                    lookFromJson(p));
            bounds = box(json.get("bounds"), "bounds");
            var stateName = string(json.get("state"), "state");
            state = Arrays.stream(LobbyInstallation.State.values()).filter(s -> s.name().equals(stateName)).findFirst()
                    .orElseThrow(() -> new Malformed("未知安装状态 " + stateName));
            if (!json.has("plan") || !json.get("plan").isJsonObject()) throw new Malformed("缺少 plan");
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
        return new LobbyInstallation(seq, dimension, pack, planFromJson(json.getAsJsonObject("plan"), bounds), state);
    }

    // ---- plan ----

    /** Everything but {@code bounds}, which {@code pack.json} keeps at the top level. */
    public static JsonObject planToJson(LobbyPlan plan) {
        var json = new JsonObject();
        var triggers = new JsonArray();
        for (var t : plan.triggers()) {
            var o = function(t.function());
            if (t.block() != null) { o.add("block", cell(t.block())); o.addProperty("block_id", t.blockId()); }
            o.add("anchor", point(t.anchor()));
            triggers.add(o);
        }
        json.add("triggers", triggers);
        var models = new JsonArray();
        for (var m : plan.models()) { var o = function(m.function()); o.add("point", point(m.point())); models.add(o); }
        json.add("models", models);
        var points = new JsonObject();
        plan.points().forEach((f, list) -> {
            var a = new JsonArray(); list.forEach(p -> a.add(point(p))); points.add(f.id(), a);
        });
        json.add("points", points);
        var zones = new JsonObject();
        plan.zones().forEach((f, list) -> {
            var a = new JsonArray(); list.forEach(z -> a.add(zone(z))); zones.add(f.id(), a);
        });
        json.add("zones", zones);
        var lights = new JsonArray();
        plan.altarLights().forEach(c -> lights.add(cell(c)));
        json.add("altar_lights", lights);
        var texts = new JsonArray();
        for (var t : plan.texts()) {
            var o = function(t.function());
            if (t.sign() != null) o.add("sign", cell(t.sign()));
            o.add("anchor", point(t.anchor()));
            texts.add(o);
        }
        json.add("texts", texts);
        // Optional: packs without seats (all of them before issue #160) read and write as before.
        if (!plan.seats().isEmpty()) {
            var seats = new JsonObject();
            plan.seats().forEach((f, list) -> {
                var a = new JsonArray(); list.forEach(seat -> a.add(seat(seat))); seats.add(f.id(), a);
            });
            json.add("seats", seats);
        }
        // Optional too (design 4.6): the ranked archive stands, each the stand's point and its rank, in stand order.
        if (!plan.archiveRanks().isEmpty()) {
            var ranks = new JsonArray();
            for (var stand : plan.points(LobbyFunction.ARCHIVE_SLOT)) {
                var rank = plan.archiveRanks().get(stand);
                if (rank == null) continue;
                var o = new JsonObject(); o.add("point", point(stand)); o.addProperty("rank", rank); ranks.add(o);
            }
            json.add("archive_ranks", ranks);
        }
        // Optional (design 自定义假人 7): styled person stands and the custom figures, in stand order.
        if (!plan.standStyles().isEmpty()) {
            var styles = new JsonArray();
            for (var f : CreditStands.STYLED_FUNCTIONS)
                for (var stand : plan.points(f)) {
                    var style = plan.standStyles().get(stand);
                    if (style != null) styles.add(styleToJson(stand, style));
                }
            json.add("stand_styles", styles);
        }
        if (!plan.figures().isEmpty()) {
            var figures = new JsonArray();
            for (var stand : plan.points(LobbyFunction.FIGURE_SLOT)) plan.figure(stand).ifPresent(figure -> figures.add(figureToJson(figure)));
            json.add("figures", figures);
        }
        return json;
    }

    private static JsonObject styleToJson(Point stand, StandStyle style) {
        var o = new JsonObject();
        o.add("point", point(stand));
        o.addProperty("look", style.look().id);
        o.addProperty("hittable", style.hittable());
        o.addProperty("pose", style.pose().id);
        if (style.wearsAnything()) {
            var gear = new JsonArray();
            for (var item : style.gear()) {
                if (item == null) gear.add(com.google.gson.JsonNull.INSTANCE); else gear.add(item);
            }
            o.add("gear", gear);
        }
        return o;
    }

    private static JsonObject figureToJson(Figure figure) {
        var o = new JsonObject();
        o.add("point", point(figure.point()));
        if (!figure.who().name().isEmpty()) o.addProperty("name", figure.who().name());
        identityToJson(figure.who(), o);
        if (!figure.detail().isEmpty()) o.addProperty("detail", figure.detail());
        return o;
    }

    public static LobbyPlan planFromJson(JsonObject json, Box bounds) throws PackException {
        try {
            var triggers = new ArrayList<Trigger>();
            for (var e : list(json, "triggers")) {
                var o = object(e, "triggers");
                Cell block = o.has("block") ? cell(o.get("block"), "block") : null;
                String blockId = o.has("block_id") ? string(o.get("block_id"), "block_id") : null;
                triggers.add(new Trigger(function(o), block, blockId, point(o.get("anchor"), "anchor")));
            }
            var models = new ArrayList<Model>();
            for (var e : list(json, "models")) {
                var o = object(e, "models");
                models.add(new Model(function(o), point(o.get("point"), "point")));
            }
            var points = new EnumMap<LobbyFunction, List<Point>>(LobbyFunction.class);
            for (var entry : byFunction(json, "points").entrySet()) {
                var list = new ArrayList<Point>();
                for (var p : array(entry.getValue(), "points", MAX_ITEMS)) list.add(point(p, "points"));
                points.put(entry.getKey(), list);
            }
            var zones = new EnumMap<LobbyFunction, List<Zone>>(LobbyFunction.class);
            for (var entry : byFunction(json, "zones").entrySet()) {
                var list = new ArrayList<Zone>();
                for (var z : array(entry.getValue(), "zones", MAX_ITEMS)) list.add(zone(z));
                zones.put(entry.getKey(), list);
            }
            var lights = new ArrayList<Cell>();
            for (var e : list(json, "altar_lights")) lights.add(cell(e, "altar_lights"));
            var texts = new ArrayList<TextSlot>();
            for (var e : list(json, "texts")) {
                var o = object(e, "texts");
                texts.add(new TextSlot(function(o), o.has("sign") ? cell(o.get("sign"), "sign") : null, point(o.get("anchor"), "anchor")));
            }
            var seats = new EnumMap<LobbyFunction, List<Seat>>(LobbyFunction.class);
            for (var entry : byFunction(json, "seats").entrySet()) {
                var list = new ArrayList<Seat>();
                for (var e : array(entry.getValue(), "seats", MAX_ITEMS)) list.add(seat(e));
                seats.put(entry.getKey(), list);
            }
            var ranks = new HashMap<Point, Integer>();
            for (var e : list(json, "archive_ranks")) {
                var o = object(e, "archive_ranks");
                ranks.put(point(o.get("point"), "point"), integer(o.get("rank"), "rank"));
            }
            return new LobbyPlan(bounds, triggers, models, points, zones, lights, texts, seats, ranks, standStyles(json, points), figures(json, points));
        } catch (Malformed | RuntimeException e) {
            throw broken(e);
        }
    }

    /**
     * The {@code stand_styles} of a plan whose stands are {@code points}, read leniently: a pack is not refused for
     * them. An entry that is not an object, names no styled stand or a stand already styled goes; an unknown look or
     * pose, or a {@code hittable} that is no boolean, is the default's; an item of the gear that is not an item's JSON
     * text, too long to keep or nested deeper than {@link #MAX_GEAR_NESTING}, leaves its slot empty.
     */
    private static Map<Point, StandStyle> standStyles(JsonObject json, Map<LobbyFunction, List<Point>> points) throws Malformed {
        var stands = new HashSet<Point>();
        for (var f : CreditStands.STYLED_FUNCTIONS) stands.addAll(points.getOrDefault(f, List.of()));
        var out = new HashMap<Point, StandStyle>();
        for (var e : list(json, "stand_styles")) {
            if (!e.isJsonObject()) continue;
            var o = e.getAsJsonObject();
            var stand = loosePoint(o.get("point"));
            if (stand == null || !stands.contains(stand) || out.containsKey(stand)) continue;
            var style = StandStyle.DEFAULT;
            var look = looseString(o.get("look"));
            if (look != null) style = style.withLook(StandLook.byId(look).orElse(style.look()));
            var hittable = o.get("hittable");
            if (hittable != null && hittable.isJsonPrimitive() && hittable.getAsJsonPrimitive().isBoolean()) style = style.withHittable(hittable.getAsBoolean());
            var pose = looseString(o.get("pose"));
            if (pose != null) style = style.withPose(StandPose.byId(pose).orElse(style.pose()));
            out.put(stand, style.withGear(gear(o.get("gear"))));
        }
        return out;
    }

    /**
     * The deepest an item text of the gear may nest objects and arrays: far deeper than any real item's appearance,
     * shallow enough that nothing reading it later (Gson, the item codecs) runs out of stack.
     */
    static final int MAX_GEAR_NESTING = 64;

    /** Six item texts, as {@link #standStyles} reads them; all empty unless an array of six. */
    private static List<String> gear(JsonElement element) {
        var out = new ArrayList<String>(StandStyle.NO_GEAR);
        if (!(element instanceof JsonArray array) || array.size() != StandStyle.SLOTS) return out;
        for (int i = 0; i < StandStyle.SLOTS; i++) {
            var text = looseString(array.get(i));
            if (text == null || !StandStyle.fits(text)) continue;
            // Opaque to the pack, but it must at least be an item's JSON: an object naming its item.
            var item = strictJson(text, MAX_GEAR_NESTING);
            if (item != null && item.isJsonObject() && looseString(item.getAsJsonObject().get("id")) != null) out.set(i, text);
        }
        return out;
    }

    /**
     * {@code text} as the one JSON value it is, nested no deeper than {@code nesting}; null when it is not. Read
     * strictly, with the reader itself counting the depth: Gson's usual lenient reading takes comments and unquoted
     * text, which a count made beside it would have to read the same way to be worth anything.
     */
    static JsonElement strictJson(String text, int nesting) {
        try {
            var reader = new JsonReader(new StringReader(text));
            reader.setStrictness(Strictness.STRICT);
            reader.setNestingLimit(nesting);
            var value = JsonParser.parseReader(reader);
            return reader.peek() == JsonToken.END_DOCUMENT ? value : null;
        } catch (RuntimeException | IOException | StackOverflowError notJson) {
            return null;
        }
    }

    /**
     * The {@code figures} of a plan whose stands are {@code points}, read leniently like {@link #standStyles}: one that
     * is not an object, names no figure stand or one already given goes; names, detail and page are
     * {@link Figure#sanitized}, and {@code uuid} and {@code skin} cleaned as a credit's.
     */
    private static List<Figure> figures(JsonObject json, Map<LobbyFunction, List<Point>> points) throws Malformed {
        var stands = new HashSet<>(points.getOrDefault(LobbyFunction.FIGURE_SLOT, List.of()));
        var given = new HashSet<Point>();
        var out = new ArrayList<Figure>();
        for (var e : list(json, "figures")) {
            if (!e.isJsonObject()) continue;
            var o = e.getAsJsonObject();
            var stand = loosePoint(o.get("point"));
            if (stand == null || !stands.contains(stand) || !given.add(stand)) continue;
            var name = looseString(o.get("name"));
            var who = new Credit(name == null ? "" : name, looseString(o.get("account")), uuid(o.get("uuid")), skin(o.get("skin")), page(o.get("page")));
            out.add(new Figure(stand, who, looseString(o.get("detail"))).sanitized());
        }
        return out;
    }

    private static Point loosePoint(JsonElement element) {
        try {
            return point(element, "point");
        } catch (Malformed broken) {
            return null;
        }
    }

    // ---- text ----

    public static JsonObject parse(String text) throws PackException {
        try {
            var element = JsonParser.parseString(text);
            if (!element.isJsonObject()) throw new PackException("pack.json 不是 JSON 对象");
            return element.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new PackException("pack.json 不是合法的 JSON：" + e.getMessage(), e);
        }
    }

    /** Two-space indentation; arrays of plain values stay on one line. Ends with a newline. */
    public static String write(JsonElement json) {
        var out = new StringBuilder();
        write(out, json, "");
        return out.append('\n').toString();
    }

    private static void write(StringBuilder out, JsonElement json, String indent) {
        String inner = indent + "  ";
        if (json.isJsonObject()) {
            var entries = json.getAsJsonObject().entrySet();
            if (entries.isEmpty()) { out.append("{}"); return; }
            out.append("{\n");
            var it = entries.iterator();
            while (it.hasNext()) {
                var e = it.next();
                out.append(inner).append(GSON.toJson(e.getKey())).append(": ");
                write(out, e.getValue(), inner);
                out.append(it.hasNext() ? ",\n" : "\n");
            }
            out.append(indent).append('}');
        } else if (json.isJsonArray()) {
            var array = json.getAsJsonArray();
            if (array.isEmpty()) { out.append("[]"); return; }
            boolean flat = array.asList().stream().allMatch(e -> e.isJsonPrimitive() || e.isJsonNull());
            if (flat) {
                out.append('[');
                for (int i = 0; i < array.size(); i++) out.append(i == 0 ? "" : ", ").append(GSON.toJson(array.get(i)));
                out.append(']');
                return;
            }
            out.append("[\n");
            for (int i = 0; i < array.size(); i++) {
                out.append(inner);
                write(out, array.get(i), inner);
                out.append(i + 1 < array.size() ? ",\n" : "\n");
            }
            out.append(indent).append(']');
        } else {
            out.append(GSON.toJson(json));
        }
    }

    // ---- writing helpers ----

    private static JsonObject function(LobbyFunction f) {
        var o = new JsonObject();
        o.addProperty("function", f.id());
        return o;
    }
    private static JsonArray cell(Cell c) {
        var a = new JsonArray(); a.add(c.x()); a.add(c.y()); a.add(c.z()); return a;
    }
    private static JsonArray point(Point p) {
        var a = new JsonArray(); a.add(p.x()); a.add(p.y()); a.add(p.z()); a.add(p.yaw()); return a;
    }
    private static JsonObject box(Box b) {
        var o = new JsonObject(); o.add("min", cell(b.min())); o.add("max", cell(b.max())); return o;
    }
    private static final Comparator<Cell> CELL_ORDER =
            Comparator.comparingInt(Cell::y).thenComparingInt(Cell::z).thenComparingInt(Cell::x);
    private static JsonObject zone(Zone zone) {
        var o = new JsonObject();
        switch (zone) {
            case Zone.Floor f -> {
                o.addProperty("type", "floor");
                var cells = new JsonArray();
                f.floor().stream().sorted(CELL_ORDER).forEach(c -> cells.add(cell(c)));
                o.add("cells", cells);
            }
            case Zone.Volume v -> {
                o.addProperty("type", "box");
                o.add("min", cell(v.box().min()));
                o.add("max", cell(v.box().max()));
            }
        }
        return o;
    }

    private static JsonObject seat(Seat seat) {
        var o = new JsonObject();
        switch (seat) {
            case Seat.Ride ride -> {
                o.addProperty("type", "ride");
                o.add("anchor", point(ride.anchor()));
                o.addProperty("capacity", ride.capacity());
            }
            case Seat.Bed bed -> {
                o.addProperty("type", "bed");
                o.add("head", cell(bed.head()));
            }
        }
        return o;
    }

    // ---- reading helpers; Malformed carries a Chinese reason ----

    private static final class Malformed extends Exception {
        Malformed(String message) { super(message, null, false, false); }
    }

    private static PackException broken(Exception e) {
        if (e instanceof Malformed) return new PackException("pack.json 内容不合法：" + e.getMessage());
        return new PackException("pack.json 内容不合法：" + e, e);
    }

    private static LobbyFunction function(JsonObject o) throws Malformed {
        var id = string(o.get("function"), "function");
        return LobbyFunction.byId(id).orElseThrow(() -> new Malformed("未知功能 " + id));
    }
    private static Map<LobbyFunction, JsonElement> byFunction(JsonObject json, String key) throws Malformed {
        var result = new EnumMap<LobbyFunction, JsonElement>(LobbyFunction.class);
        if (!json.has(key)) return result;
        var element = json.get(key);
        if (!element.isJsonObject()) throw new Malformed(key + " 应当是对象");
        for (var e : element.getAsJsonObject().entrySet()) {
            var f = LobbyFunction.byId(e.getKey()).orElseThrow(() -> new Malformed("未知功能 " + e.getKey()));
            result.put(f, e.getValue());
        }
        return result;
    }
    private static Zone zone(JsonElement element) throws Malformed {
        var o = object(element, "zones");
        var type = string(o.get("type"), "type");
        return switch (type) {
            case "floor" -> {
                var cells = new HashSet<Cell>();
                for (var c : array(o.get("cells"), "cells", MAX_CELLS)) cells.add(cell(c, "cells"));
                yield new Zone.Floor(cells);
            }
            case "box" -> new Zone.Volume(new Box(cell(o.get("min"), "min"), cell(o.get("max"), "max")));
            default -> throw new Malformed("未知区域类型 " + type);
        };
    }
    private static Seat seat(JsonElement element) throws Malformed {
        var o = object(element, "seats");
        var type = string(o.get("type"), "type");
        return switch (type) {
            case "ride" -> {
                int capacity = integer(o.get("capacity"), "capacity");
                if (capacity < 1 || capacity > 2) throw new Malformed("席位容量应为 1 或 2：" + capacity);
                yield new Seat.Ride(point(o.get("anchor"), "anchor"), capacity);
            }
            case "bed" -> new Seat.Bed(cell(o.get("head"), "head"));
            default -> throw new Malformed("未知席位类型 " + type);
        };
    }
    private static List<JsonElement> list(JsonObject json, String key) throws Malformed {
        return json.has(key) ? array(json.get(key), key, MAX_ITEMS) : List.of();
    }
    private static List<JsonElement> array(JsonElement element, String what, int max) throws Malformed {
        if (element == null || !element.isJsonArray()) throw new Malformed(what + " 应当是数组");
        var array = element.getAsJsonArray();
        if (array.size() > max) throw new Malformed(what + " 有 " + array.size() + " 项，超过上限 " + max);
        return array.asList();
    }
    private static JsonObject object(JsonElement element, String what) throws Malformed {
        if (element == null || !element.isJsonObject()) throw new Malformed(what + " 的元素应当是对象");
        return element.getAsJsonObject();
    }
    private static String string(JsonElement element, String what) throws Malformed {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString())
            throw new Malformed(what + " 应当是字符串");
        var s = element.getAsString();
        if (s.length() > MAX_STRING) throw new Malformed(what + " 太长");
        return s;
    }
    private static String optionalString(JsonObject json, String key) throws Malformed {
        return json.has(key) && !json.get(key).isJsonNull() ? string(json.get(key), key) : null;
    }
    private static boolean bool(JsonElement element, String what) throws Malformed {
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isBoolean()) throw new Malformed(what + " 应为 true 或 false");
        return element.getAsBoolean();
    }
    private static int integer(JsonElement element, String what) throws Malformed {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new Malformed(what + " 应当是整数");
        try {
            return element.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new Malformed(what + " 应当是整数：" + element);
        }
    }
    private static double real(JsonElement element, String what) throws Malformed {
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber())
            throw new Malformed(what + " 应当是数字");
        double d = element.getAsDouble();
        if (!Double.isFinite(d)) throw new Malformed(what + " 不是有限数字");
        return d;
    }
    private static Cell cell(JsonElement element, String what) throws Malformed {
        var a = array(element, what, 3);
        if (a.size() != 3) throw new Malformed(what + " 应当是 [x, y, z]");
        return new Cell(integer(a.get(0), what), integer(a.get(1), what), integer(a.get(2), what));
    }
    private static Point point(JsonElement element, String what) throws Malformed {
        var a = array(element, what, 4);
        if (a.size() != 4) throw new Malformed(what + " 应当是 [x, y, z, 朝向]");
        return new Point(real(a.get(0), what), real(a.get(1), what), real(a.get(2), what), (float) real(a.get(3), what));
    }
    private static Box box(JsonElement element, String what) throws Malformed {
        var o = object(element, what);
        var min = cell(o.get("min"), what + ".min");
        var max = cell(o.get("max"), what + ".max");
        if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) throw new Malformed(what + " 的 min 大于 max");
        return new Box(min, max);
    }
}
