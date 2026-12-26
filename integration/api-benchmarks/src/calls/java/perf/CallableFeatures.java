package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class CallableFeatures {
    private int input = 1234;
    private Features features;

    @Setup
    public void setup() {
        features = new Features();
        if (!generic().equals("T") || suspended() != input || features.suspended(4321) != 4321) {
            throw new AssertionError("Invalid metadata or continuation result");
        }
    }

    @Benchmark public String generic() { return features.generic(); }
    @Benchmark public int suspended() { return features.suspended(input); }
}
