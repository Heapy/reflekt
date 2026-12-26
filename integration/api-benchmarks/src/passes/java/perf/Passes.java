package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class Passes {
    private int index;

    @Setup
    public void verify() {
        if (!literalFlag() || !"number".equals(literalProperty())) throw new AssertionError();
    }

    @Benchmark public boolean literalFlag() { return LiteralsKt.literalFlag(); }
    @Benchmark public String literalProperty() { return LiteralsKt.literalProperty(index); }
}
