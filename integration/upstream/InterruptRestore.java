import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Run as a standalone process. No compiler plugin or Kotlin dependencies. */
public final class InterruptRestore {
    private static final RuntimeException FAILURE = new RuntimeException("interrupt hook");

    private static final class Waiter extends Thread {
        final ReentrantLock lock = new ReentrantLock();
        final boolean fail;
        boolean restoredUnderLock;
        boolean returned;
        boolean heldAfterFailure;
        Throwable unexpected;

        Waiter(boolean fail) {
            this.fail = fail;
            setDaemon(true);
        }

        @Override public void interrupt() {
            if (Thread.currentThread() == this) {
                restoredUnderLock = lock.isHeldByCurrentThread();
                if (fail) throw FAILURE;
            }
            super.interrupt();
        }

        @Override public void run() {
            try {
                lock.lock();
                try {
                    returned = true;
                    if (!isInterrupted()) throw new AssertionError("Lost interruption");
                } finally {
                    lock.unlock();
                }
            } catch (Throwable problem) {
                if (problem != FAILURE) unexpected = problem;
                heldAfterFailure = lock.isHeldByCurrentThread();
                if (heldAfterFailure) lock.unlock(); // Clean up outside the ordinary lock/try/finally.
            }
        }

        void awaitPark() throws InterruptedException {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!lock.hasQueuedThread(this) || getState() != State.WAITING || isInterrupted()) {
                if (System.nanoTime() - deadline >= 0) throw new AssertionError("Waiter did not park");
                Thread.sleep(1);
            }
        }

        void probe() throws InterruptedException {
            lock.lock();
            try {
                start();
                awaitPark();
                interrupt();
                awaitPark(); // Consume the interrupt before releasing the contended lock.
            } finally {
                lock.unlock();
            }
            join(10_000);
            if (isAlive() || lock.isLocked()) throw new AssertionError("Incomplete cleanup");
            if (unexpected != null) throw new AssertionError(unexpected);
            System.out.printf("throw=%s callbackUnderLock=%s returned=%s heldAfterFailure=%s%n",
                    fail, restoredUnderLock, returned, heldAfterFailure);
        }
    }

    public static void main(String[] args) throws InterruptedException {
        new Waiter(false).probe();
        new Waiter(true).probe();
    }
}
