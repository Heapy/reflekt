package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class AnnotationSearch {
    private final AnnotationLookup lookup = new AnnotationLookup();

    @Setup
    public void setup() {
        if (find() != 456) throw new AssertionError();
    }
    @Benchmark public int find() { return lookup.find(); }
}
