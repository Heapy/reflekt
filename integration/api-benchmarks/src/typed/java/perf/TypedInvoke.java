package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class TypedInvoke {
    @Param({"1", "32"}) public int count;

    private TypedRoute<?>[] routes;
    private int cursor;
    private String handle;

    @Setup
    public void setup() {
        if (count != 1 && count != 32) throw new IllegalArgumentException();
        routes = new TypedRoute<?>[count];
        for (int i = 0; i < count; i++) {
            Object value = TypedReceiversKt.receiver(i);
            String expected = i == 0 ? "perf.Sample" : "perf.TypedSample" + i;
            if (!expected.equals(value.getClass().getName())) throw new AssertionError(expected);
            routes[i] = new TypedRoute<>(value);
            if (i == 0) handle = routes[i].getHandle();
            if (!handle.equals(routes[i].getHandle())) throw new AssertionError("Mixed handle types");
        }
        cursor = 0;
        for (int i = 0; i < count * 2; i++) {
            if (invoke() != i % count + 1) throw new AssertionError("Invalid dispatch at " + i);
        }
        cursor = 0;
    }

    @Benchmark
    public int invoke() {
        return routes[cursor++ & (routes.length - 1)].invoke();
    }

    private void probe() {
        AllocationProbe.result = invoke();
    }

    public static void main(String[] args) {
        TypedInvoke fixture = new TypedInvoke();
        fixture.count = Integer.parseInt(args[0]);
        fixture.setup();
        System.out.print(fixture.count + " " + fixture.handle);
        if (args.length == 1) {
            System.out.println();
            return;
        }
        System.out.print(" ");
        AllocationProbe.run(args, fixture::probe);
        if (AllocationProbe.result != fixture.count) throw new AssertionError("Wrong typed result");
    }
}
