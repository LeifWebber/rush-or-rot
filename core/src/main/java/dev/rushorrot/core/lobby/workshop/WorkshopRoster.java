package dev.rushorrot.core.lobby.workshop;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Who was granted a workshop role by hand (issue 145): the builders and the workshop administrators, by UUID, each with
 * the name last seen so offline members can still be shown. Immutable; every change returns a new roster. The two lists
 * are independent: an administrator is a builder through {@link WorkshopAccess}, not by also being listed here.
 */
public record WorkshopRoster(Map<UUID, String> builders, Map<UUID, String> admins) {
    public static final WorkshopRoster EMPTY = new WorkshopRoster(Map.of(), Map.of());

    public enum Role { BUILDER, ADMIN }

    public WorkshopRoster {
        builders = freeze(builders);
        admins = freeze(admins);
    }

    /** Members of {@code role} in the order they were granted. */
    public Map<UUID, String> members(Role role) { return role == Role.ADMIN ? admins : builders; }

    public boolean has(Role role, UUID player) { return members(role).containsKey(player); }

    /** The cached name of {@code player} from either list. */
    public Optional<String> name(UUID player) {
        return Optional.ofNullable(admins.getOrDefault(player, builders.get(player)));
    }

    /** Adds {@code player} to {@code role}, or refreshes its name; the same roster when nothing changes. */
    public WorkshopRoster grant(Role role, UUID player, String name) {
        Objects.requireNonNull(player);
        checkName(name);
        if (name.equals(members(role).get(player))) return this;
        var changed = new LinkedHashMap<>(members(role));
        changed.put(player, name);
        return with(role, changed);
    }

    /**
     * Removes {@code player} from {@code role}; the same roster when it was not there. A workshop administrator who
     * loses that role stays a builder: taking away publishing should not throw them out of the draft they build in.
     */
    public WorkshopRoster revoke(Role role, UUID player) {
        if (!has(role, player)) return this;
        var name = members(role).get(player);
        var changed = new LinkedHashMap<>(members(role));
        changed.remove(player);
        var out = with(role, changed);
        return role == Role.ADMIN && !out.has(Role.BUILDER, player) ? out.grant(Role.BUILDER, player, name) : out;
    }

    /** Refreshes the cached name wherever {@code player} is listed (players can rename their account). */
    public WorkshopRoster renamed(UUID player, String name) {
        checkName(name);
        var out = this;
        for (var role : Role.values()) if (out.has(role, player)) out = out.grant(role, player, name);
        return out;
    }

    private WorkshopRoster with(Role role, Map<UUID, String> changed) {
        return role == Role.ADMIN ? new WorkshopRoster(builders, changed) : new WorkshopRoster(changed, admins);
    }

    private static void checkName(String name) {
        if (name == null || name.isBlank()) throw new IllegalArgumentException("名单里的玩家需要名字");
    }

    private static Map<UUID, String> freeze(Map<UUID, String> members) {
        var copy = new LinkedHashMap<UUID, String>();
        for (var entry : members.entrySet()) {
            checkName(entry.getValue());
            copy.put(Objects.requireNonNull(entry.getKey()), entry.getValue());
        }
        return Collections.unmodifiableMap(copy);
    }
}
