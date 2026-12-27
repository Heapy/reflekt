package stress;

import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.II_Result;

@JCStressTest
@State
@Outcome(id = {"0, 42", "42, 42"}, expect = Expect.ACCEPTABLE, desc = "Only the shared handle gains access.")
@Outcome(expect = Expect.FORBIDDEN, desc = "Lost grant or grant leaked to a distinct equal handle.")
public class AccessVisibility {
    private final AccessState state = new AccessState();

    @Actor public void grant() { state.grant(); }
    @Actor public void observe(II_Result r) { r.r1 = state.read(); }
    @Arbiter public void after(II_Result r) { r.r2 = state.read(); }
}
