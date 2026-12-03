package dev.hardrush.gametest;

import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.record.ProgressWrite;
import dev.hardrush.combat.CombatRuntime;
import dev.hardrush.record.ProgressRuntime;
import dev.hardrush.combat.MonsterCombatRuntime;
import dev.hardrush.protection.ProtectionRuntime;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.round.PlayerSkin;
import dev.hardrush.round.RoundSession;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;

/** Test-mod-only temporary bindings; each restores the exact previous production binding, or holds a round beside it. */
public final class RuntimeFixtures {
    public interface Scope extends AutoCloseable {@Override void close();}
    private RuntimeFixtures(){}
    @SuppressWarnings("unchecked") private static Runnable restore(Class<?> type,MinecraftServer server){
        try{var f=type.getDeclaredField("BINDINGS");f.setAccessible(true);var bindings=(Map<MinecraftServer,Object>)f.get(null);var prior=bindings.get(server);
            return ()->{if(prior==null)bindings.remove(server);else bindings.put(server,prior);};
        }catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    public static CombatRuntime.Scope combat(MinecraftServer server,CombatRuntime.RoundAccess access,Consumer<CombatEvent> events){java.util.Objects.requireNonNull(events);var restore=restore(CombatRuntime.class,server);CombatRuntime.configure(server,access,(event,blow)->events.accept(event));return restore::run;}
    /** As {@link #combat}, handing each event the native blow behind it while it lands. */
    public static CombatRuntime.Scope combatBlows(MinecraftServer server,CombatRuntime.RoundAccess access,java.util.function.BiConsumer<CombatEvent,CombatRuntime.Blow> events){var restore=restore(CombatRuntime.class,server);CombatRuntime.configure(server,access,events);return restore::run;}
    /**
     * A formal round of the test's own beside the server's and any other test's; it answers only for its own
     * participants and rounds, so tests holding one each across ticks may run side by side.
     */
    public static MonsterCombatRuntime.Scope monsterCombat(MinecraftServer server,MonsterCombatRuntime.Access access){return MonsterCombatRuntime.bind(server,access);}
    public static Scope protection(MinecraftServer server,ProtectionRuntime.Access access){var restore=restore(ProtectionRuntime.class,server);ProtectionRuntime.configure(server,access);return restore::run;}
    public static Scope progress(MinecraftServer server,ProgressRuntime.Eligibility access,Consumer<ProgressWrite> writes){var restore=restore(ProgressRuntime.class,server);ProgressRuntime.configure(server,access,writes);return restore::run;}
    public static Scope duskPact(MinecraftServer server,dev.hardrush.pact.DuskPactRuntime.Access access){
        var restore=restore(dev.hardrush.pact.DuskPactRuntime.class,server);
        dev.hardrush.pact.DuskPactRuntime.configure(server,access);
        return ()->{dev.hardrush.pact.DuskPactRuntime.close(server);restore.run();};
    }
    public static final String TEST_MOD_VERSION="test";
    /** A session with test defaults: silent diagnostics, no restored checkpoint, no server difficulty. */
    public static RoundSession session(Path database,MonotonicClock clock,Executor callbacks){return new RoundSession(database,clock,callbacks,(message,error)->{},false,"",()->null,TEST_MOD_VERSION);}
    /** A mid-round entry (RUNNING/RESCUE only) with an unknown skin; timing starts once the landing is confirmed online. */
    public static void join(RoundSession session,UUID playerId,String name,Consumer<RoundSession.Reply> reply){session.requestJoin(playerId,name,(PlayerSkin)null,reply);}
}
