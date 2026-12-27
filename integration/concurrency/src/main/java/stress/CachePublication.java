package stress;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.II_Result;

@JCStressTest
@State
@Outcome(id = {"-1, 42", "42, 42"}, expect = Expect.ACCEPTABLE, desc = "Read before or after publication.")
@Outcome(expect = Expect.FORBIDDEN, desc = "Lost entry, wrong identity or stale payload.")
public class CachePublication {
    private final CacheState state = new CacheState();

    @Actor public void publish() { state.publish(); }
    @Actor public void observe(II_Result r) { r.r1 = state.read(); }
    @Arbiter public void after(II_Result r) { r.r2 = state.read(); }
}
