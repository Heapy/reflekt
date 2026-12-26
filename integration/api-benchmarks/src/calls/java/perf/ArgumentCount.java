package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class ArgumentCount {
    @Param({"0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"})
    public int count;

    private int input = 1234;
    private Arity calls;

    @Setup
    public void setup() {
        calls = new Arity(count);
        if (invoke() != 456 + count * input) throw new AssertionError("Wrong result for " + count);
    }

    @Benchmark public int invoke() { return calls.invoke(input); }
}
