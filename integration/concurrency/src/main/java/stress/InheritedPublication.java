package stress;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.III_Result;

@JCStressTest
@State
@Outcome(id = "42, 42, 1", expect = Expect.ACCEPTABLE, desc = "Shared declaration and separate access views.")
@Outcome(expect = Expect.FORBIDDEN, desc = "Distinct, stale or incomplete metadata.")
public class InheritedPublication {
    private final MemberState state = new MemberState(true);

    @Actor public void members(III_Result r) { r.r1 = state.read(0); }
    @Actor public void constructors(III_Result r) { r.r2 = state.read(1); }
    @Arbiter public void after(III_Result r) { r.r3 = state.sameSnapshot() ? 1 : 0; }
}
