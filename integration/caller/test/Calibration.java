package perf;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Include every control call across cold class linking and normal tier transitions. */
public final class Calibration {
    public static void main(String[] args) throws Exception {
        MethodHandle zero = MethodHandles.privateLookupIn(CallerAllocation.class, MethodHandles.lookup())
            .findVirtual(CallerAllocation.class, "zeroControl", MethodType.methodType(long.class));
        CallerAllocation.run(args, Calibration.class, state -> {
            long[] deltas = new long[256];
            try {
                for (int i = 0; i < deltas.length; i++) deltas[i] = (long) zero.invokeExact(state);
            } catch (Throwable ex) {
                throw new AssertionError(ex);
            }
            for (int i = 0; i < deltas.length; i++) {
                if (deltas[i] != 0) throw new AssertionError("Cold primitive control " + i + " allocated " + deltas[i]);
            }
            return () -> state.value = 7;
        });
    }
}
