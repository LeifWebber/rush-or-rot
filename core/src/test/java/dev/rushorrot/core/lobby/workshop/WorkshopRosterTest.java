package dev.rushorrot.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.workshop.WorkshopAccess.Facts;
import dev.rushorrot.core.lobby.workshop.WorkshopAccess.Grant;
import dev.rushorrot.core.lobby.workshop.WorkshopRoster.Role;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WorkshopRosterTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2);

    @Test
    void grantAndRevokeKeepTheListsApart() {
        var roster = WorkshopRoster.EMPTY.grant(Role.BUILDER, A, "Alex").grant(Role.ADMIN, B, "Bea");
        assertTrue(roster.has(Role.BUILDER, A));
        assertFalse(roster.has(Role.ADMIN, A));
        assertTrue(roster.has(Role.ADMIN, B));
        assertFalse(roster.has(Role.BUILDER, B));
        var revoked = roster.revoke(Role.ADMIN, B);
        assertFalse(revoked.has(Role.ADMIN, B));
        assertTrue(revoked.has(Role.BUILDER, A));
        assertSame(revoked, revoked.revoke(Role.ADMIN, B), "revoking an absent member changes nothing");
        assertSame(roster, roster.grant(Role.BUILDER, A, "Alex"), "granting again with the same name changes nothing");
    }

    @Test
    void aRevokedAdministratorStaysABuilder() {
        var revoked = WorkshopRoster.EMPTY.grant(Role.ADMIN, B, "Bea").revoke(Role.ADMIN, B);
        assertFalse(revoked.has(Role.ADMIN, B));
        assertTrue(revoked.has(Role.BUILDER, B), "losing the administrator role keeps the builder role");
        assertEquals("Bea", revoked.name(B).orElseThrow());
        assertFalse(revoked.revoke(Role.BUILDER, B).has(Role.BUILDER, B), "the builder page then takes that away too");
    }

    @Test
    void namesAreCachedAndRefreshed() {
        var roster = WorkshopRoster.EMPTY.grant(Role.BUILDER, A, "Alex").grant(Role.ADMIN, A, "Alex");
        assertEquals("Alex", roster.name(A).orElseThrow());
        var renamed = roster.renamed(A, "Alexa");
        assertEquals("Alexa", renamed.builders().get(A));
        assertEquals("Alexa", renamed.admins().get(A));
        assertTrue(renamed.name(B).isEmpty());
        assertSame(renamed, renamed.renamed(B, "Bea"), "renaming somebody unlisted changes nothing");
    }

    @Test
    void membersKeepTheGrantOrderAndCannotBeChangedFromOutside() {
        var roster = WorkshopRoster.EMPTY.grant(Role.BUILDER, B, "Bea").grant(Role.BUILDER, A, "Alex");
        assertEquals(List.of(B, A), List.copyOf(roster.members(Role.BUILDER).keySet()));
        assertThrows(UnsupportedOperationException.class, () -> roster.builders().put(A, "x"));
        assertThrows(IllegalArgumentException.class, () -> roster.grant(Role.ADMIN, A, " "));
    }

    @Test
    void fourLevelOperatorsAreAdministratorsAndTwoLevelOnesNothing() {
        var owner = new Facts(true, false, false, false, false);
        assertEquals(Grant.OPERATOR, WorkshopAccess.admin(owner));
        assertEquals(Grant.OPERATOR, WorkshopAccess.builder(owner));
        var nobody = new Facts(false, false, false, false, false);
        assertEquals(Grant.NONE, WorkshopAccess.admin(nobody));
        assertEquals(Grant.NONE, WorkshopAccess.builder(nobody));
        assertFalse(Grant.NONE.granted());
    }

    @Test
    void everySourceCountsAndOnlyTheRosterIsRevocable() {
        var adminNode = new Facts(false, true, false, false, true);
        assertEquals(Grant.PLUGIN, WorkshopAccess.admin(adminNode));
        assertEquals(Grant.PLUGIN, WorkshopAccess.builder(adminNode));
        assertFalse(Grant.PLUGIN.revocable());
        var buildNode = new Facts(false, false, true, false, false);
        assertEquals(Grant.NONE, WorkshopAccess.admin(buildNode));
        assertEquals(Grant.PLUGIN, WorkshopAccess.builder(buildNode));
        var listedAdmin = new Facts(false, false, false, true, true);
        assertEquals(Grant.ROSTER, WorkshopAccess.of(Role.ADMIN, listedAdmin));
        assertEquals(Grant.ADMIN_ROSTER, WorkshopAccess.of(Role.BUILDER, listedAdmin), "an administrator is a builder whatever the builder list says");
        assertFalse(Grant.ADMIN_ROSTER.revocable());
        var listedBuilder = new Facts(false, false, false, false, true);
        assertEquals(Grant.ROSTER, WorkshopAccess.builder(listedBuilder));
        assertTrue(Grant.ROSTER.revocable());
        assertEquals(Grant.NONE, WorkshopAccess.admin(listedBuilder));
    }
}
