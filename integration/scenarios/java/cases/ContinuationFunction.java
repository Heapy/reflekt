package cases;

import kotlin.coroutines.Continuation;
import kotlin.jvm.functions.Function1;

// Implements the JVM signature of suspend () -> Int without Kotlin's SuspendFunction marker.
final class ContinuationFunction implements Function1<Continuation<? super Integer>, Object> {
    @Override public Object invoke(Continuation<? super Integer> completion) {
        return 17;
    }
}
