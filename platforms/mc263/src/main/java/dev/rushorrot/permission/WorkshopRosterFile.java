package dev.rushorrot.permission;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster.Role;
import dev.rushorrot.lobby.pack.LobbyStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.UUID;

/**
 * {@code <world>/rush_or_rot/workshop/permissions.json}: the workshop roster, readable and editable by hand while the server
 * is stopped. Each list holds {@code {"uuid": ..., "name": ...}} entries; the name is only a cache for showing offline
 * members. Written to a temporary file and moved into place.
 *
 * <pre>{@code
 * {
 *   "builders": [ { "uuid": "...", "name": "Alex" } ],
 *   "admins":   [ { "uuid": "...", "name": "Steve" } ]
 * }
 * }</pre>
 */
public final class WorkshopRosterFile {
    public static final String RELATIVE = "rush_or_rot/workshop/permissions.json";

    /** The file can be read but does not hold a roster. */
    public static final class Malformed extends Exception {
        Malformed(String message) { super(message); }
    }

    private WorkshopRosterFile() {}

    public static Path of(Path worldRoot) { return worldRoot.resolve(RELATIVE); }

    /** The roster in {@code file}; empty when there is no file. */
    public static WorkshopRoster read(Path file) throws IOException, Malformed {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return WorkshopRoster.EMPTY;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new Malformed(file.getFileName() + " 不是普通文件");
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    public static void write(Path file, WorkshopRoster roster) throws IOException {
        LobbyStorage.writeAtomically(file, new ByteArrayInputStream(format(roster).getBytes(StandardCharsets.UTF_8)));
    }

    static WorkshopRoster parse(String text) throws Malformed {
        try {
            var json = JsonParser.parseString(text).getAsJsonObject();
            var builders = new LinkedHashMap<UUID, String>();
            var admins = new LinkedHashMap<UUID, String>();
            read(json, "builders", builders);
            read(json, "admins", admins);
            return new WorkshopRoster(builders, admins);
        } catch (RuntimeException malformed) {
            throw new Malformed("工坊名单格式错误：" + malformed.getMessage());
        }
    }

    static String format(WorkshopRoster roster) {
        var json = new JsonObject();
        json.add("builders", list(roster, Role.BUILDER));
        json.add("admins", list(roster, Role.ADMIN));
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(json) + "\n";
    }

    private static void read(JsonObject json, String key, LinkedHashMap<UUID, String> into) {
        var list = json.get(key);
        if (list == null || list.isJsonNull()) return;
        for (var element : list.getAsJsonArray()) {
            var entry = element.getAsJsonObject();
            var id = UUID.fromString(entry.get("uuid").getAsString());
            var name = entry.has("name") && !entry.get("name").isJsonNull() ? entry.get("name").getAsString().strip() : "";
            // A hand-added entry may leave the name out; the UUID still grants, and the first login fills it in.
            into.put(id, name.isEmpty() ? id.toString().substring(0, 8).toLowerCase(Locale.ROOT) : name);
        }
    }

    private static JsonArray list(WorkshopRoster roster, Role role) {
        var out = new JsonArray();
        for (var member : roster.members(role).entrySet()) {
            var entry = new JsonObject();
            entry.addProperty("uuid", member.getKey().toString());
            entry.addProperty("name", member.getValue());
            out.add(entry);
        }
        return out;
    }
}
