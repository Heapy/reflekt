package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@Fork(3)
@State(Scope.Thread)
public class ApiCalls {
    private int input = 1234;
    private Workload calls;

    @Setup
    public void setup() {
        calls = new Workload(Sample.class, new Sample(456));
        if (construct().getNumber() != input || findAndConstruct().getNumber() != input ||
            invoke() != 456 + input || findAndInvoke() != 456 + input ||
            invokeDefault() != 463 || read() != 456 || !metadata()) {
            throw new AssertionError("Different behavior across engines");
        }
    }

    @Benchmark public Sample construct() { return calls.construct(input); }
    @Benchmark public Sample findAndConstruct() { return calls.findAndConstruct(input); }
    @Benchmark public int invoke() { return calls.invoke(input); }
    @Benchmark public int findAndInvoke() { return calls.findAndInvoke(input); }
    @Benchmark public int invokeDefault() { return calls.invokeDefault(); }
    @Benchmark public int read() { return calls.read(); }
    @Benchmark public boolean metadata() { return calls.metadata(); }

    // Validate the classpath and implementation outside JMH, never in the measured methods.
    public static void main(String[] args) {
        ApiCalls instance = new ApiCalls();
        instance.setup();
        instance.calls.checkHandles(args[0].equals("reflektLite"));
    }
}
