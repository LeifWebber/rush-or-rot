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

/** A roster change counts only once it is on disk (issue 145). */
class WorkshopRostersCommitTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    @Test
    void aFailedSaveChangesNothingAndARetryReallyTriesAgain(@TempDir Path world) throws Exception {
        var file = WorkshopRosterFile.of(world);
        // A regular file where the workshop directory belongs: the write cannot create its directory.
        Files.createDirectories(file.getParent().getParent());
        Files.writeString(file.getParent(), "in the way");
        var service = WorkshopRosters.detached(file, WorkshopRoster.EMPTY, false);
        var granted = WorkshopRoster.EMPTY.grant(Role.BUILDER, A, "Alex");
        assertNotNull(service.commit(granted), "The failure is reported");
        assertEquals(WorkshopRoster.EMPTY, service.current(), "…and the roster in memory is unchanged");

        Files.delete(file.getParent());
        assertNull(service.commit(granted), "The same change succeeds once the disk lets it");
        assertEquals(granted, service.current());
        assertEquals(granted, WorkshopRosterFile.read(file), "…and is what a restart reads");
    }

    @Test
    void anUnreadableFileIsKeptAsideOnceBeforeTheFirstSave(@TempDir Path world) throws Exception {
        var file = WorkshopRosterFile.of(world);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{ not json", StandardCharsets.UTF_8);
        var broken = file.resolveSibling(file.getFileName() + ".broken");
        var service = WorkshopRosters.detached(file, WorkshopRoster.EMPTY, true);
        var granted = WorkshopRoster.EMPTY.grant(Role.BUILDER, A, "Alex");
        assertNull(service.commit(granted));
        assertEquals("{ not json", Files.readString(broken), "The unreadable file is kept as .broken");
        assertEquals(granted, WorkshopRosterFile.read(file));
        assertNull(service.commit(granted.revoke(Role.BUILDER, A)));
        assertEquals("{ not json", Files.readString(broken), "…and never overwritten by a later save");
    }
}
