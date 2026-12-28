package io.heapy.reflekt.index;

import java.util.IdentityHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RejectedExecutionException;

/** Link the coordinator before the first claim. Only contenders for one target share a signal. */
final class Publication extends CountDownLatch implements ForkJoinPool.ManagedBlocker {
    private static final IdentityHashMap<Object, Thread> owners = new IdentityHashMap<>();
    private static final IdentityHashMap<Thread, Publication> waiting = new IdentityHashMap<>();
    private static final IdentityHashMap<Object, Publication> contested = new IdentityHashMap<>(1);
    private final Thread owner;

    private Publication(Thread owner) {
        super(1);
        this.owner = owner;
    }

    static void claim(Object target) {
        Thread current = Thread.currentThread();
        for (;;) {
            Publication signal;
            synchronized (owners) {
                Thread publisher = owners.get(target);
                if (publisher == null) {
                    owners.put(target, current);
                    return;
                }
                checkCycle(publisher, current);
                signal = contested.get(target);
                if (signal == null) {
                    signal = new Publication(publisher);
                    contested.put(target, signal);
                }
                waiting.put(current, signal);
            }
            signal.awaitRelease(current);
        }
    }

    private static void checkCycle(Thread owner, Thread current) {
        while (owner != null) {
            if (owner == current) throw new IllegalStateException("Recursive Reflekt initialization");
            Publication next = waiting.get(owner);
            owner = next == null || next.isReleasable() ? null : next.owner;
        }
    }

    static void release(Object target) {
        Publication signal;
        synchronized (owners) {
            owners.remove(target);
            signal = contested.remove(target);
        }
        if (signal != null) signal.countDown();
    }

    private void awaitRelease(Thread current) {
        boolean interrupted = Thread.interrupted();
        boolean saturated = false;
        try {
            while (!isReleasable()) {
                try {
                    if (saturated) await();
                    else ForkJoinPool.managedBlock(this);
                } catch (RejectedExecutionException fullPool) {
                    // A pool at its thread limit cannot compensate for this waiter.
                    saturated = true;
                } catch (InterruptedException pending) {
                    interrupted = true;
                }
            }
        } finally {
            synchronized (owners) {
                waiting.remove(current);
            }
            // Thread.interrupt can run application code. Restore before claiming the target.
            if (interrupted) current.interrupt();
        }
    }

    @Override public boolean isReleasable() {
        return getCount() == 0;
    }

    @Override public boolean block() throws InterruptedException {
        await();
        return true;
    }
}
