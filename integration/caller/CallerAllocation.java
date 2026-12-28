package perf;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.function.Function;

/** One JMH thread state per worker, one JVM per trial. All barriers are outside the measured loops. */
final class CallerAllocation {
    private static final ThreadMXBean COUNTER = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
    private static final int CONTROL = 4096;
    // Resolve the diagnostics at class initialization. HotSpot can otherwise allocate both
    // strings and their backing arrays when a worker triggers OSR in the control loop.
    private static final String COUNTER_ERROR = "Thread allocation counters unavailable";
    private static final String TRACKING_ERROR = "Requires per-thread allocation tracking";

    private final long id = Thread.currentThread().getId();
    volatile int value;
    volatile Object object;

    private long bytes() {
        long count = COUNTER.getThreadAllocatedBytes(id);
        if (count < 0) throw new IllegalStateException(COUNTER_ERROR);
        return count;
    }

    private long zeroControl() {
        long start = bytes();
        for (int i = 0; i < CONTROL; i++) value = i;
        return bytes() - start;
    }

    private long positiveControl() {
        long start = bytes();
        for (int i = 0; i < CONTROL; i++) object = new byte[64];
        return bytes() - start;
    }

    private String sample(CyclicBarrier group, Runnable call, int count, int warmup, int batches) throws Exception {
        long[] samples = new long[batches];
        for (int i = 0; i < 4; i++) {
            zeroControl();
            positiveControl();
        }
        // Warm the primitive loop past tiered compilation before enforcing a zero-byte delta.
        for (int i = 0; i < 64; i++) zeroControl();
        group.await(30, TimeUnit.SECONDS);
        long zero = zeroControl();
        long positive = positiveControl();
        for (int i = -warmup; i < batches; i++) {
            group.await(30, TimeUnit.SECONDS);
            long start = bytes();
            for (int j = 0; j < count; j++) call.run();
            long allocated = bytes() - start;
            if (i >= 0) samples[i] = allocated;
        }
        StringBuilder record = new StringBuilder();
        record.append(id).append(' ').append(CONTROL).append(' ').append(zero)
              .append(' ').append(positive).append(' ').append(count);
        for (long sample : samples) record.append(' ').append(sample);
        return record.toString();
    }

    static void run(String[] args, Class<?> benchmark, Function<CallerAllocation, Runnable> bind) throws Exception {
        if (COUNTER == null || !COUNTER.isThreadAllocatedMemorySupported()) {
            throw new IllegalStateException(TRACKING_ERROR);
        }
        if (!COUNTER.isThreadAllocatedMemoryEnabled()) COUNTER.setThreadAllocatedMemoryEnabled(true);
        Path jar = Path.of(benchmark.getProtectionDomain().getCodeSource().getLocation().toURI());
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar));
        int workers = Integer.parseInt(args[5]);
        int count = Integer.parseInt(args[6]);
        int warmup = Integer.parseInt(args[7]);
        int batches = Integer.parseInt(args[8]);
        var barrier = new CyclicBarrier(workers);
        var executor = Executors.newFixedThreadPool(workers);
        var trials = new ArrayList<Future<String>>();
        try {
            System.out.printf("%s %s %s %s %s %s %d %d %d %d%n", args[0], args[1], args[2], args[3], args[4],
                              HexFormat.of().formatHex(digest), workers, count, warmup, batches);
            for (int i = 0; i < workers; i++) {
                trials.add(executor.submit(() -> {
                    var thread = new CallerAllocation();
                    return thread.sample(barrier, bind.apply(thread), count, warmup, batches);
                }));
            }
            for (var trial : trials) System.out.println(trial.get(150, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }
}
