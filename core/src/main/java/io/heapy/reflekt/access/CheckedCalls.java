package io.heapy.reflekt.access;

import kotlin.jvm.functions.*;
import kotlin.jvm.internal.FunctionBase;

// FunctionBase supplies the Kotlin arity check. The JVM has one invoke descriptor per arity.
// Both handle representations forward through call so each read observes its own grant.
interface CheckedCalls extends FunctionBase,
        Function0, Function1, Function2, Function3, Function4, Function5, Function6, Function7, Function8,
        Function9, Function10, Function11, Function12, Function13, Function14, Function15, Function16,
        Function17, Function18, Function19, Function20, Function21, Function22 {
    Object call(Object... args);

    @Override default Object invoke() { return call(); }
    @Override default Object invoke(Object a) { return call(a); }
    @Override default Object invoke(Object a, Object b) { return call(a, b); }
    @Override default Object invoke(Object a, Object b, Object c) { return call(a, b, c); }
    @Override default Object invoke(Object a, Object b, Object c, Object d) { return call(a, b, c, d); }

    @Override default Object invoke(Object a, Object b, Object c, Object d, Object e) {
        return call(a, b, c, d, e);
    }

    @Override default Object invoke(Object a, Object b, Object c, Object d, Object e, Object f) {
        return call(a, b, c, d, e, f);
    }

    @Override default Object invoke(Object a, Object b, Object c, Object d, Object e, Object f, Object g) {
        return call(a, b, c, d, e, f, g);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h) {
        return call(a, b, c, d, e, f, g, h);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i) {
        return call(a, b, c, d, e, f, g, h, i);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i,
            Object j) {
        return call(a, b, c, d, e, f, g, h, i, j);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k) {
        return call(a, b, c, d, e, f, g, h, i, j, k);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q, Object r) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q, Object r, Object s) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q, Object r, Object s,
            Object t) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q, Object r, Object s, Object t,
            Object u) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t, u);
    }

    @Override default Object invoke(
            Object a, Object b, Object c, Object d, Object e, Object f, Object g, Object h, Object i, Object j,
            Object k, Object l, Object m, Object n, Object o, Object p, Object q, Object r, Object s, Object t,
            Object u, Object v) {
        return call(a, b, c, d, e, f, g, h, i, j, k, l, m, n, o, p, q, r, s, t, u, v);
    }
}
