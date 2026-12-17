package dev.rushorrot.core.admin;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class ServerActorsTest {
    @Test void theServerReadsAsItselfWithWhatMadeItAct() {
        assertEquals(Optional.of("服务器（规则升级）"), ServerActors.name("server:rules-upgrade"));
        assertEquals(Optional.of("服务器（故障自动处理）"), ServerActors.name("server:auto-recovery"));
        assertEquals(Optional.of("服务器"), ServerActors.name("server:something-new"));
        assertEquals(Optional.of("服务器"), ServerActors.name("server:"));
    }

    @Test void peopleAreNotTheServer() {
        assertEquals(Optional.empty(), ServerActors.name("console:Server"));
        assertEquals(Optional.empty(), ServerActors.name("entity:" + java.util.UUID.randomUUID()));
        assertEquals(Optional.empty(), ServerActors.name("servers:x"));
        assertEquals(Optional.empty(), ServerActors.name(null));
    }
}
