package stress;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.III_Result;

@JCStressTest
@State
@Outcome(id = "42, 42, 1", expect = Expect.ACCEPTABLE, desc = "One complete member table.")
@Outcome(expect = Expect.FORBIDDEN, desc = "Unlinked handle, inconsistent typed dispatch or incomplete metadata.")
public class RetainedPublication {
    private final RetainedState state = new RetainedState();

    @Actor public void members(III_Result r) { r.r1 = state.read(0); }
    @Actor public void constructors(III_Result r) { r.r2 = state.read(1); }
    @Arbiter public void after(III_Result r) { r.r3 = state.sameSnapshot() ? 1 : 0; }
}
