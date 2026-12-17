package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.CampErrand.Assembly;
import dev.rushorrot.core.lobby.CampErrand.Situation;
import dev.rushorrot.core.round.ParticipantRole;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** docs/plan/营地去处引导.md 1–2 and 4.3. */
class CampErrandTest {
    private static Optional<CampErrand> monster(boolean totem, boolean departing) {
        return CampErrand.of(new Situation(ParticipantRole.MONSTER_LOBBY, totem, departing, Assembly.CLOSED));
    }
    private static Optional<CampErrand> human(ParticipantRole role, Assembly assembly) {
        return CampErrand.of(new Situation(role, false, false, assembly));
    }

    @Test void aCampMonsterGoesHunting() {
        assertEquals(Optional.of(CampErrand.HUNT), monster(false, false));
    }

    @Test void aTotemHolderGoesToTheAltar() {
        assertEquals(Optional.of(CampErrand.ALTAR), monster(true, false));
    }

    @Test void aDepartingMonsterHasNowhereToGo() {
        assertEquals(Optional.empty(), monster(false, true));
        assertEquals(Optional.empty(), monster(true, true));
    }

    @Test void whoeverMayPrepareOrJoinIsAlwaysCalledToTheAssembly() {
        for (var role : new ParticipantRole[]{null, ParticipantRole.LOBBY}) {
            assertEquals(Optional.of(CampErrand.ASSEMBLY), human(role, Assembly.PREPARE));
            assertEquals(Optional.of(CampErrand.ASSEMBLY), human(role, Assembly.JOIN));
        }
    }

    @Test void aClosedAssemblyIsNobodysErrand() {
        assertEquals(Optional.empty(), human(null, Assembly.CLOSED));
        for (var role : new ParticipantRole[]{ParticipantRole.HUMAN_ACTIVE, ParticipantRole.MONSTER_DEPLOYED,
                ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED})
            assertEquals(Optional.empty(), human(role, Assembly.CLOSED), role.name());
    }

    @Test void lines() {
        assertEquals("前往 **集结区** 准备 · 看定位栏标记", CampErrand.ASSEMBLY.line(Assembly.PREPARE, true));
        assertEquals("前往 **集结区** 中途加入", CampErrand.ASSEMBLY.line(Assembly.JOIN, false));
        assertEquals("前往 **怪物庭院** 追猎", CampErrand.HUNT.line(Assembly.CLOSED, false));
        assertEquals("前往 **复生祭坛** 复生 · 看定位栏标记", CampErrand.ALTAR.line(Assembly.CLOSED, true));
    }
}
