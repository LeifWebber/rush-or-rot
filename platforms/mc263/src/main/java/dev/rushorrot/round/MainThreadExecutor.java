package dev.rushorrot.round;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;

/** Never enter vanilla doRunTask from an IO caller, even while the server is stopping. */
public final class MainThreadExecutor implements Executor {
    private final Thread owner;
    private final BooleanSupplier accepting;
    private final Consumer<Runnable> enqueue;

    MainThreadExecutor(Thread owner, BooleanSupplier accepting, Consumer<Runnable> enqueue) {
        this.owner=Objects.requireNonNull(owner);
        this.accepting=Objects.requireNonNull(accepting);
        this.enqueue=Objects.requireNonNull(enqueue);
    }

    public static MainThreadExecutor forServer(MinecraftServer server) {
        return new MainThreadExecutor(server.getRunningThread(), ()->!server.isStopped(),
                task->server.schedule(new TickTask(server.getTickCount(),task)));
    }

    @Override public void execute(Runnable task) { execute(task,()->{}); }

    /** Rejection may complete a future on the submitting thread, but never touches native state. */
    public void execute(Runnable task, Runnable rejected) {
        Objects.requireNonNull(task);Objects.requireNonNull(rejected);
        if(Thread.currentThread()==owner) task.run();
        else enqueue(task,rejected);
    }

    /**
     * Completions that never run inside the call that started their work. A future already complete when its callback
     * is attached fires on the attaching thread; {@link #execute} would run it inline on the owner, before the caller
     * has finished the state the callback builds on. Here the owner queues too, like any IO caller.
     */
    public Executor deferred() { return task->enqueue(Objects.requireNonNull(task),()->{}); }

    private void enqueue(Runnable task, Runnable rejected) {
        if(!accepting.getAsBoolean()) rejected.run();
        else enqueue.accept(()->{if(accepting.getAsBoolean())task.run();else rejected.run();});
    }
}
