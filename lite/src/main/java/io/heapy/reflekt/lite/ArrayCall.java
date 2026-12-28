package io.heapy.reflekt.lite;

import kotlin.reflect.KCallable;

/** Forward an indexed call without the array copy that Kotlin's spread operator would insert. */
final class ArrayCall {
    private ArrayCall() {}

    static <R> R invoke(KCallable<R> target, Object[] args) {
        return target.call(args);
    }
}
