package space.yuna.boost;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Function;
import net.minecraft.server.level.ChunkTaskPriorityQueueSorter;
import net.minecraft.util.Unit;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.thread.ProcessorHandle;
import space.yuna.boost.mixin.SorterMessageAccessor;

public final class DirectMain {
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.directMain"));

    public static final boolean TICKETS = Boolean.getBoolean("unium.directTickets");
    public static final LongAdder tickets = new LongAdder();

    public static void ticket(Runnable task) {
        tickets.increment();
        task.run();
    }

    static final long BUDGET_NANOS = (long) (TicketGovernor.number("unium.directMainMs", 12) * 1_000_000);
    private static final ProcessorHandle<Unit> DONE = ProcessorHandle.of("unium direct main done", unit -> {
    });
    private static final List<Lane> LANES = new CopyOnWriteArrayList<>();
    private static volatile boolean stopping;
    /** nanoTime of the last tick end, or zero before the first tick. */
    private static volatile long lastTickEnd;
    private static final long TICKING_NANOS = 250_000_000L;

    static final boolean LEFTOVER = !"false".equals(System.getProperty("unium.directMainLeftover"));

    private static volatile boolean inTick;

    /** Startup and shutdown cannot depend on a future tick to drain work. */
    private static boolean limited() {
        long last = lastTickEnd;
        return !stopping && !(inTick && LEFTOVER) && last != 0 && System.nanoTime() - last < TICKING_NANOS;
    }

    public static void tick(boolean begins) {
        inTick = begins;
    }

    /** Server thread only. Blocking waits bypass the budget. */
    public static boolean leftover(Object executor) {
        Lane l = lane(executor);
        if (!LEFTOVER || l == null || l.queue.isEmpty() || l.blocking == 0 && limited()) return false;
        l.run();
        return true;
    }
    public static final LongAdder tasks = new LongAdder(), runs = new LongAdder(), deferred = new LongAdder(), nanos = new LongAdder();

    private DirectMain() {
    }

    private static final class Lane {
        final BlockableEventLoop<Runnable> main;
        final ConcurrentLinkedQueue<Runnable> queue = new ConcurrentLinkedQueue<>();
        final AtomicBoolean scheduled = new AtomicBoolean();
        /** Server-thread budget state for the current drain round. */
        boolean spent;
        /** Server-thread managedBlock nesting depth. */
        int blocking;

        Lane(BlockableEventLoop<Runnable> main) {
            this.main = main;
        }

        void schedule() {
            if (scheduled.compareAndSet(false, true)) main.tell(this::run);
        }

        void run() {
            scheduled.set(false);
            if (spent && blocking == 0 && limited()) return;
            long t0 = System.nanoTime(), end = t0 + BUDGET_NANOS;
            int n = 0;
            Runnable task;
            while ((task = queue.poll()) != null) {
                inside++;
                try {
                    task.run();
                } finally {
                    inside--;
                }
                n++;
                if (blocking == 0 && System.nanoTime() >= end && limited()) {
                    if (!queue.isEmpty()) {
                        spent = true;
                        deferred.increment();
                    }
                    break;
                }
            }
            if (n > 0) {
                runs.increment();
                tasks.add(n);
                nanos.add(System.nanoTime() - t0);
            }
        }
    }

    public static ProcessorHandle<ChunkTaskPriorityQueueSorter.Message<Runnable>> handle(ProcessorHandle<ChunkTaskPriorityQueueSorter.Message<Runnable>> vanilla,
                                                                                         BlockableEventLoop<Runnable> main) {
        Lane lane = new Lane(main);
        LANES.add(lane);
        return new ProcessorHandle<>() {
            @Override
            public String name() {
                return vanilla.name();
            }

            @Override
            @SuppressWarnings("unchecked")
            public void tell(ChunkTaskPriorityQueueSorter.Message<Runnable> message) {
                // The bypassed sorter needs no completion notification.
                Function<ProcessorHandle<Unit>, Runnable> task = (Function<ProcessorHandle<Unit>, Runnable>) ((SorterMessageAccessor) (Object) message).unium$task();
                lane.queue.add(task.apply(DONE));
                lane.schedule();
            }

            @Override
            public void close() {
                vanilla.close();
            }
        };
    }

    private static Lane lane(Object executor) {
        for (Lane l : LANES) if (l.main == executor) return l;
        return null;
    }

    /** Server-thread nesting depth of direct steps. */
    private static int inside;
    public static final LongAdder notLoaded = new LongAdder();

    /** Entity listener registration can otherwise wait on the chunk this step is promoting to FULL. */
    public static boolean insideStep(Object executor, java.util.function.BooleanSupplier done) {
        if (!ENABLED || inside == 0) return false;
        Lane l = lane(executor);
        if (l != null && !l.queue.isEmpty() && !done.getAsBoolean()) {
            l.blocking++;
            try {
                l.run();
            } finally {
                l.blocking--;
            }
        }
        if (done.getAsBoolean()) return false;
        notLoaded.increment();
        return true;
    }

    public static String state() {
        StringBuilder b = new StringBuilder(ENABLED ? "direct steps:" : "direct steps off");
        for (Lane l : LANES) b.append(" [waiting ").append(l.queue.size()).append(", runner posted ").append(l.scheduled.get()).append(", limit used ").append(l.spent)
                .append(", inside waits ").append(l.blocking).append(']');
        return b.append(" in a tick ").append(inTick).append(", stopping ").append(stopping).append(", inside steps ").append(inside).toString();
    }

    public static boolean chunkExecutor(Object executor) {
        return lane(executor) != null;
    }

    public static void blockBegins(Object executor) {
        Lane l = lane(executor);
        if (l == null) return;
        l.blocking++;
        if (!l.queue.isEmpty()) l.run(); // The awaited chunk may need a step from this queue.
    }

    public static void blockEnds(Object executor) {
        Lane l = lane(executor);
        if (l != null && l.blocking > 0) l.blocking--;
    }

    public static void tickEnd() {
        lastTickEnd = System.nanoTime();
        for (Lane l : LANES) {
            l.spent = false;
            if (!l.queue.isEmpty()) l.schedule();
        }
    }

    public static void stopping(boolean now) {
        stopping = now;
        if (now) for (Lane l : LANES) if (!l.queue.isEmpty()) l.schedule();
    }

    /** Called before level creation and after level shutdown. */
    static void clear() {
        LANES.clear();
        stopping = false;
        inTick = false;
        inside = 0;
        lastTickEnd = 0;
    }

    public static String summary() {
        long r = runs.sum();
        return ENABLED ? "chunk steps of the server thread taken directly " + tasks.sum() + " (" + r + " runs, " + nanos.sum() / 1_000_000 + " ms, "
                + deferred.sum() + "x the rest left for the next tick, " + notLoaded.sum() + " waits inside a step answered 'not there')" + (TICKETS ? ", player tickets handed out directly " + tickets.sum() : "")
                : "chunk steps of the server thread through the sorter" + (TICKETS ? ", player tickets handed out directly " + tickets.sum() : "");
    }
}
