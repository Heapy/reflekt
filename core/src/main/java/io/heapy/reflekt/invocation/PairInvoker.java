package io.heapy.reflekt.invocation;

import kotlin.jvm.functions.Function1;

/** The same generated body accepts scalar slots from Function2 and a bound array from callBy. */
@FunctionalInterface
public interface PairInvoker extends Function1<Object[], Object> {
    Object invokePair(Object first, Object second);

    @Override default Object invoke(Object[] args) {
        return invokePair(args[0], args[1]);
    }
}
