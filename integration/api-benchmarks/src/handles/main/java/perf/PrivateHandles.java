package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class PrivateHandles {
    private int input = 1234;
    private RestrictedCalls calls;

    @Setup
    public void setup() {
        calls = new RestrictedCalls();
        calls.verify(null);
    }

    public static void main(String[] args) {
        new RestrictedCalls().verify(args[0]);
        System.out.println("verified " + args[0]);
    }

    @Benchmark public Object findFunction() { return calls.findFunction(); }
    @Benchmark public Object findProperty() { return calls.findProperty(); }
    @Benchmark public int invoke() { return calls.invoke(input); }
    @Benchmark public int read() { return calls.read(); }
}
