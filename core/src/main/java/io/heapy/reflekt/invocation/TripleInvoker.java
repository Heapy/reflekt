package io.heapy.reflekt.invocation;

import kotlin.jvm.functions.Function1;

/** Checked bodies accept three bound slots directly. The array entry must have identical semantics. */
@FunctionalInterface
public interface TripleInvoker extends Function1<Object[], Object> {
    Object invokeTriple(Object first, Object second, Object third);

    @Override default Object invoke(Object[] args) {
        return invokeTriple(args[0], args[1], args[2]);
    }
}
