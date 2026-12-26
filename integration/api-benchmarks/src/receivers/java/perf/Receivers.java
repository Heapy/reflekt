package perf;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class Receivers {
    @State(Scope.Benchmark)
    public static class Shared {
        @Param({"1", "32", "256", "1024"})
        public int count;

        Route[] routes;
        PairRoute[] pairs;

        @Setup
        public void setup() {
            if (count < 1 || Integer.bitCount(count) != 1) throw new AssertionError(count);
            Endpoint[] endpoints = HandlersKt.endpoints();
            routes = new Route[count];
            pairs = new PairRoute[count];
            for (int i = 0; i < count; i++) {
                Route route = routes[i] = new Route(endpoints[i]);
                pairs[i] = new PairRoute(endpoints[i]);
                int expected = 1000 + i + 1234;
                if (pairs[i].invoke(1234, 17) != expected - 17 || route.direct(1234) != expected || route.invoke(1234) != expected ||
                    route.findAndInvoke(1234) != expected) throw new AssertionError("Wrong result at " + i);
            }
        }
    }

    private int cursor;
    private int input = 1234;
    private int delta = 17;

    private Route next(Shared shared) { return shared.routes[cursor++ & (shared.count - 1)]; }
    @Benchmark public int direct(Shared shared) { return next(shared).direct(input); }
    @Benchmark public int invoke(Shared shared) { return next(shared).invoke(input); }
    @Benchmark public int invokePair(Shared shared) {
        return shared.pairs[cursor++ & (shared.count - 1)].invoke(input, delta);
    }
    @Benchmark public int findAndInvoke(Shared shared) { return next(shared).findAndInvoke(input); }
}
