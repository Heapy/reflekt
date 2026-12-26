package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Every operation rotates through the same 32 different receiver and callable implementations. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class DispatchCalls {
    private int cursor;
    private int input = 1234;
    private Route[] routes;

    @Setup
    public void setup() {
        routes = DispatchKt.routes();
        if (routes.length != 32) throw new AssertionError();
        for (int i = 0; i < routes.length; i++) {
            Route route = routes[i];
            int base = 1000 + i;
            if (route.direct(input) != base + input || route.invoke(input) != base + input ||
                route.findAndInvoke(input) != base + input || route.invokeDefault() != base + 7 ||
                route.read() != base) throw new AssertionError("Wrong result at route " + i);
        }
    }

    private Route next() { return routes[cursor++ & 31]; }
    @Benchmark public int direct() { return next().direct(input); }
    @Benchmark public int invoke() { return next().invoke(input); }
    @Benchmark public int findAndInvoke() { return next().findAndInvoke(input); }
    @Benchmark public int invokeDefault() { return next().invokeDefault(); }
    @Benchmark public int read() { return next().read(); }

    public static void main(String[] args) {
        long start = System.nanoTime();
        Route[] routes = DispatchKt.routes();
        int result = routes[31].invoke(1234);
        long elapsed = System.nanoTime() - start;
        if (result != 2265) throw new AssertionError();
        System.out.println(elapsed);
    }
}
