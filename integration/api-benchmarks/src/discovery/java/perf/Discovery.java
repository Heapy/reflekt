package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Benchmark)
public class Discovery {
    @Setup
    public void setup() {
        var implementations = DiscoveryKt.implementations();
        var annotated = DiscoveryKt.annotated();
        if (implementations.size() != 1024 || annotated.size() != 1024 ||
            !new java.util.HashSet<>(implementations).equals(new java.util.HashSet<>(annotated))) {
            throw new AssertionError("Unexpected catalog");
        }
    }
    @Benchmark public Object annotated() { return DiscoveryKt.annotated(); }
    @Benchmark public Object implementations() { return DiscoveryKt.implementations(); }
}
