package io.heapy.reflekt.invocation;

import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

// A JVM callable reference implements raw Function. Preserve its arity without a spread or a second call adapter.
final class FunctionZero extends SharedFunction implements Function0 {
    private final Function0<?> body;

    FunctionZero(Class<?> owner, String name, String signature, Function0<?> body) {
        super(0, owner, name, signature);
        this.body = body;
    }

    @Override public Object invoke() { return body.invoke(); }
}

final class FunctionOne extends SharedFunction implements Function1 {
    private final Function1<Object, ?> body;

    FunctionOne(Class<?> owner, String name, String signature, Function1<Object, ?> body) {
        super(1, owner, name, signature);
        this.body = body;
    }

    @Override public Object invoke(Object a) { return body.invoke(a); }
}

final class FunctionTwo extends SharedFunction implements Function2 {
    private final Function2<Object, Object, ?> body;

    FunctionTwo(Class<?> owner, String name, String signature, Function2<Object, Object, ?> body) {
        super(2, owner, name, signature);
        this.body = body;
    }

    @Override public Object invoke(Object a, Object b) { return body.invoke(a, b); }
}
