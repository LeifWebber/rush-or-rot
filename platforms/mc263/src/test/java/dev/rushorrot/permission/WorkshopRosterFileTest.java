package dev.rushorrot.permission;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.workshop.WorkshopRoster;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster.Role;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkshopRosterFileTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @Test
    void aWrittenRosterIsReadBackAsARestartWould(@TempDir Path world) throws Exception {
        var file = WorkshopRosterFile.of(world);
        assertEquals(world.resolve("rush_or_rot/workshop/permissions.json"), file);
        assertEquals(WorkshopRoster.EMPTY, WorkshopRosterFile.read(file), "No file is an empty roster");
        var roster = WorkshopRoster.EMPTY.grant(Role.BUILDER, A, "Alex").grant(Role.ADMIN, B, "Bea").grant(Role.BUILDER, B, "Bea");
        WorkshopRosterFile.write(file, roster);
        assertEquals(roster, WorkshopRosterFile.read(file));
        try (var left = Files.list(file.getParent())) {
            assertEquals(1, left.count(), "Only the roster itself remains, no temporary file");
        }
        var revoked = roster.revoke(Role.BUILDER, A);
        WorkshopRosterFile.write(file, revoked);
        assertEquals(revoked, WorkshopRosterFile.read(file), "A rewrite replaces the old roster");
    }

    @Test
    void handEditsAreReadAndAMissingNameIsFilledIn() throws Exception {
        var roster = WorkshopRosterFile.parse("""
                { "builders": [ { "uuid": "%s" } ] }
                """.formatted(A));
        assertTrue(roster.has(Role.BUILDER, A));
        assertTrue(roster.admins().isEmpty(), "A missing list is empty");
        assertFalse(roster.name(A).orElseThrow().isBlank());
    }

    @Test
    void aDamagedFileIsReportedNotTrusted(@TempDir Path world) throws Exception {
        var file = WorkshopRosterFile.of(world);
        Files.createDirectories(file.getParent());
        for (var text : new String[]{"not json", "[]", "{\"builders\": [{\"uuid\": \"nope\"}]}", "{\"admins\": 3}"}) {
            Files.writeString(file, text, StandardCharsets.UTF_8);
            assertThrows(WorkshopRosterFile.Malformed.class, () -> WorkshopRosterFile.read(file), text);
        }
    }

    @Test
    void theFormatIsStable() throws Exception {
        var text = WorkshopRosterFile.format(WorkshopRoster.EMPTY.grant(Role.ADMIN, A, "Alex"));
        assertTrue(text.contains("\"builders\": []"), text);
        assertTrue(text.contains("\"uuid\": \"" + A + "\"") && text.contains("\"name\": \"Alex\""), text);
        assertEquals(WorkshopRosterFile.parse(text), WorkshopRosterFile.parse(text));
    }
}
