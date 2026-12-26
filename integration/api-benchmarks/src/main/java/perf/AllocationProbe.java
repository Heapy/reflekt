package perf;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

/** One operation per fresh JVM. No formatting, sampling or setup work inside the measured loop. */
public final class AllocationProbe {
    private static final ThreadMXBean COUNTER = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final long THREAD = Thread.currentThread().getId();
    private static final int CONTROL = 4096;
    private static volatile Object escaped;
    static volatile int result;

    private static long bytes() {
        long value = COUNTER.getThreadAllocatedBytes(THREAD);
        if (value < 0) throw new IllegalStateException("Thread allocation accounting unavailable");
        return value;
    }

    private static long control(boolean allocate) {
        long start = bytes();
        for (int i = 0; i < CONTROL; i++) {
            if (allocate) escaped = new byte[64];
            else result = i;
        }
        return bytes() - start;
    }

    static void run(String[] args, Runnable call) {
        if (COUNTER == null || !COUNTER.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException("Requires per-thread allocation tracking");
        }
        if (!COUNTER.isThreadAllocatedMemoryEnabled()) COUNTER.setThreadAllocatedMemoryEnabled(true);
        int count = Integer.parseInt(args[1]);
        int warmups = Integer.parseInt(args[2]);
        long[] samples = new long[Integer.parseInt(args[3])];
        if (count <= 0 || count % 32 != 0 || warmups <= 0 || samples.length == 0) throw new AssertionError();
        for (int i = 0; i < 4; i++) {
            control(false);
            control(true);
        }
        long zero = control(false);
        long positive = control(true);
        if (zero != 0 || positive < 64L * CONTROL) {
            throw new AssertionError("Invalid allocation controls " + zero + ", " + positive);
        }
        for (int batch = -warmups; batch < samples.length; batch++) {
            long start = bytes();
            for (int i = 0; i < count; i++) call.run();
            long allocated = bytes() - start;
            if (batch >= 0) samples[batch] = allocated;
        }
        System.out.print(CONTROL + " " + zero + " " + positive + " " + count);
        for (long sample : samples) System.out.print(" " + sample);
        System.out.println();
    }

    public static void main(String[] args) {
        ApiCalls calls = new ApiCalls();
        calls.setup();
        Runnable task = switch (args[0]) {
            case "construct" -> () -> escaped = calls.construct();
            case "findAndConstruct" -> () -> escaped = calls.findAndConstruct();
            case "invoke" -> () -> result = calls.invoke();
            case "findAndInvoke" -> () -> result = calls.findAndInvoke();
            case "invokeDefault" -> () -> result = calls.invokeDefault();
            case "read" -> () -> result = calls.read();
            case "metadata" -> () -> result = calls.metadata() ? 1 : 0;
            default -> throw new IllegalArgumentException(args[0]);
        };
        run(args, task);
        boolean correct = switch (args[0]) {
            case "construct", "findAndConstruct" -> ((Sample) escaped).getNumber() == 1234;
            case "invokeDefault" -> result == 463;
            case "read" -> result == 456;
            case "metadata" -> result == 1;
            default -> result == 456 + 1234;
        };
        if (!correct) throw new AssertionError("Wrong result for " + args[0]);
    }
}
