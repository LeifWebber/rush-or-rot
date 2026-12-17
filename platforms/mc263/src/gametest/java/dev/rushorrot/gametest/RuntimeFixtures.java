package dev.rushorrot.gametest;

import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.record.ProgressWrite;
import dev.rushorrot.combat.CombatRuntime;
import dev.rushorrot.record.ProgressRuntime;
import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.round.PlayerSkin;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.gametest.mixin.GameTestHelperAccessor;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;

/**
 * Test-mod-only temporary bindings; each restores the exact previous production binding, or holds a round beside it.
 *
 * <p>A dimension-wide fixture ({@link #combat}, {@link #combatBlows}, {@link #protection}, {@link #progress},
 * {@link #duskPact}) replaces the server's one production binding of its runtime, and every test of the batch shares
 * that server and its thread. It is synchronous: opened and closed within one callback, innermost first. Closing one
 * out of order throws, and one still open at the start of the next server tick ends the run there, so a leak
 * reaches no further than the rest of the tick it happened in. A test that must keep one across ticks {@link #hold holds} it, which closes it when the test ends.
 */
public final class RuntimeFixtures {
    public interface Scope extends AutoCloseable {@Override void close();}
    private RuntimeFixtures(){}

    /** Who holds a scope across ticks: a running test, or a stand-in owner in {@link RuntimeFixturesGameTest}. */
    record Holder(Object owner, String name) {}

    /** One open dimension-wide binding; closing it restores what it replaced, once, if nothing opened later is open. */
    static final class Binding implements Scope, CombatRuntime.Scope {
        final MinecraftServer server; final Class<?> runtime; final Runnable restore; final Throwable opened;
        Holder holder; boolean closed;
        /** Held, and its end-of-test close found it out of order: it can no longer close itself in time. */
        boolean stranded;
        private Binding(MinecraftServer server,Class<?> runtime,Runnable restore){
            this.server=server;this.runtime=runtime;this.restore=restore;
            opened=new Throwable(runtime.getSimpleName()+" fixture opened here");
        }
        @Override public void close(){RuntimeFixtures.close(this);}
        String describe(){return runtime.getSimpleName()+" fixture"+(holder==null?"":" held by "+holder.name())+" opened at "+site(opened);}
    }

    private static final Object LOCK=new Object();
    /** Open bindings per server and runtime, innermost last. */
    private static final Map<MinecraftServer,Map<Class<?>,Deque<Binding>>> OPEN=new IdentityHashMap<>();

    static {
        // Runs before every test callback of the tick; nothing is open before this class first loads.
        ServerTickEvents.START_SERVER_TICK.register(RuntimeFixtures::verify);
    }

    @SuppressWarnings("unchecked") private static Runnable restore(Class<?> type,MinecraftServer server,String... fields){
        var restores=new ArrayList<Runnable>();
        try{
            for(var name:fields){
                var f=type.getDeclaredField(name);f.setAccessible(true);var map=(Map<MinecraftServer,Object>)f.get(null);
                var had=map.containsKey(server);var prior=map.get(server);
                restores.add(()->{if(had)map.put(server,prior);else map.remove(server);});
            }
        }catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
        return ()->restores.forEach(Runnable::run);
    }
    /** Opens a dimension-wide binding: {@code configure} installs it, {@code restore} puts back what it replaced. */
    private static Binding open(Class<?> runtime,MinecraftServer server,Runnable restore,Runnable configure){
        try{configure.run();}catch(RuntimeException|Error failure){restore.run();throw failure;}
        var binding=new Binding(server,runtime,restore);
        synchronized(LOCK){OPEN.computeIfAbsent(server,s->new HashMap<>()).computeIfAbsent(runtime,r->new ArrayDeque<>()).addLast(binding);}
        return binding;
    }
    private static void close(Binding binding){
        synchronized(LOCK){
            if(binding.closed)return;
            var stack=stack(binding.server,binding.runtime);
            var top=stack.peekLast();
            if(top!=binding){
                var failure=new IllegalStateException("Closed out of order: the "+binding.describe()+" was closed while the "
                        +top.describe()+" is still open above it; close the innermost first",binding.opened);
                failure.addSuppressed(top.opened);
                throw failure;
            }
            binding.closed=true;stack.removeLast();
            if(stack.isEmpty()){var runtimes=OPEN.get(binding.server);runtimes.remove(binding.runtime);if(runtimes.isEmpty())OPEN.remove(binding.server);}
        }
        binding.restore.run();
    }
    private static Deque<Binding> stack(MinecraftServer server,Class<?> runtime){
        return OPEN.getOrDefault(server,Map.of()).getOrDefault(runtime,new ArrayDeque<>());
    }
    /** The first frame outside this class: the fixture's caller. */
    private static String site(Throwable opened){
        for(var frame:opened.getStackTrace()){var name=frame.getClassName();if(!name.equals(RuntimeFixtures.class.getName())&&!name.startsWith(RuntimeFixtures.class.getName()+"$"))return frame.toString();}
        return "<unknown>";
    }

    /** Ends the run if a synchronous fixture outlived the callback that opened it, or a held one could not close. */
    static void verify(MinecraftServer server){
        synchronized(LOCK){
            for(var stack:OPEN.getOrDefault(server,Map.of()).values())for(var binding:stack){
                if(binding.holder==null)throw new IllegalStateException("The "+binding.describe()+" was still open at the start of the next"
                        +" server tick: close a dimension-wide fixture in the callback that opened it, or hold it with RuntimeFixtures.hold",binding.opened);
                if(binding.stranded)throw new IllegalStateException("The "+binding.describe()+" could not close when its test ended:"
                        +" something opened later was still open above it",binding.opened);
            }
        }
    }

    /**
     * Keeps a dimension-wide fixture just opened in this callback open across ticks until {@code test} ends, however
     * it ends. Only one test at a time may hold the same runtime on a server: a second fails at once, since the two
     * would overwrite each other's binding.
     */
    public static <S extends AutoCloseable> S hold(GameTestHelper test,S scope){
        var info=((GameTestHelperAccessor)test).ror$testInfo();
        hold(new Holder(info,info.id().toString()),scope,action->TestTeardown.atEnd(test,action));
        return scope;
    }
    /** {@link #hold(GameTestHelper, AutoCloseable)} for any holder; {@code atEnd} is handed the close to run once it ends. */
    static void hold(Holder holder,AutoCloseable scope,Consumer<Runnable> atEnd){
        if(!(scope instanceof Binding binding))throw new IllegalArgumentException("Only a dimension-wide fixture of RuntimeFixtures can be held: "+scope);
        synchronized(LOCK){
            var stack=stack(binding.server,binding.runtime);
            if(binding.closed||binding.holder!=null||stack.peekLast()!=binding)
                throw new IllegalStateException("Hold a fixture right after opening it, before opening another: the "+binding.describe(),binding.opened);
            for(var other:stack)if(other.holder!=null&&other.holder.owner()!=holder.owner()){
                binding.close();
                var failure=new IllegalStateException(holder.name()+" and "+other.holder.name()+" both hold the "+binding.runtime.getSimpleName()
                        +" binding of one server across ticks and would overwrite each other's; give one of them a test environment of its"
                        +" own so their batches run one after the other. Already held: "+other.describe(),binding.opened);
                failure.addSuppressed(other.opened);
                throw failure;
            }
            binding.holder=holder;
        }
        atEnd.accept(()->{
            try{binding.close();}
            catch(IllegalStateException failure){synchronized(LOCK){binding.stranded=true;}throw failure;}
        });
    }
    /** Whether a test holds a {@link #protection} binding of {@code server} across ticks. */
    public static boolean holdsProtection(MinecraftServer server){return holds(server,ProtectionRuntime.class);}
    static boolean holds(MinecraftServer server,Class<?> runtime){
        synchronized(LOCK){return stack(server,runtime).stream().anyMatch(binding->binding.holder!=null);}
    }

    /** Also restores the kill credits and event sequence it starts afresh, so a nested fixture leaves the outer one's intact. */
    public static CombatRuntime.Scope combat(MinecraftServer server,CombatRuntime.RoundAccess access,Consumer<CombatEvent> events){
        java.util.Objects.requireNonNull(events);
        return combatBlows(server,access,(event,blow)->events.accept(event));
    }
    /** As {@link #combat}, handing each event the native blow behind it while it lands. */
    public static CombatRuntime.Scope combatBlows(MinecraftServer server,CombatRuntime.RoundAccess access,java.util.function.BiConsumer<CombatEvent,CombatRuntime.Blow> events){
        return open(CombatRuntime.class,server,restore(CombatRuntime.class,server,"BINDINGS","CREDITS","SEQUENCES"),()->CombatRuntime.configure(server,access,events));
    }
    /**
     * A formal round of the test's own beside the server's and any other test's; it answers only for its own
     * participants and rounds, so tests holding one each across ticks may run side by side.
     */
    public static MonsterCombatRuntime.Scope monsterCombat(MinecraftServer server,MonsterCombatRuntime.Access access){return MonsterCombatRuntime.bind(server,access);}
    public static Scope protection(MinecraftServer server,ProtectionRuntime.Access access){
        return open(ProtectionRuntime.class,server,restore(ProtectionRuntime.class,server,"BINDINGS"),()->ProtectionRuntime.configure(server,access));
    }
    public static Scope progress(MinecraftServer server,ProgressRuntime.Eligibility access,Consumer<ProgressWrite> writes){
        return open(ProgressRuntime.class,server,restore(ProgressRuntime.class,server,"BINDINGS"),()->ProgressRuntime.configure(server,access,writes));
    }
    public static Scope duskPact(MinecraftServer server,dev.rushorrot.pact.DuskPactRuntime.Access access){
        var restore=restore(dev.rushorrot.pact.DuskPactRuntime.class,server,"BINDINGS");
        return open(dev.rushorrot.pact.DuskPactRuntime.class,server,()->{dev.rushorrot.pact.DuskPactRuntime.close(server);restore.run();},
                ()->dev.rushorrot.pact.DuskPactRuntime.configure(server,access));
    }
    public static final String TEST_MOD_VERSION="test";
    /** A session with test defaults: silent diagnostics, no restored checkpoint, no server difficulty. */
    public static RoundSession session(Path database,MonotonicClock clock,Executor callbacks){return new RoundSession(database,clock,callbacks,(message,error)->{},false,"",()->null,TEST_MOD_VERSION,dev.rushorrot.RulesVersion.version());}
    /** A mid-round entry (RUNNING/RESCUE only) with an unknown skin; timing starts once the landing is confirmed online. */
    public static void join(RoundSession session,UUID playerId,String name,Consumer<RoundSession.Reply> reply){session.requestJoin(playerId,name,(PlayerSkin)null,reply);}
}
