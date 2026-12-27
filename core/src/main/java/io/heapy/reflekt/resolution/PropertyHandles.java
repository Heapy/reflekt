package io.heapy.reflekt.resolution;

import io.heapy.reflekt.access.Accessor;
import kotlin.Unit;
import kotlin.reflect.*;

final class Getter0<V> extends Accessor<V, V, KProperty0<V>> implements KProperty0.Getter<V> {
    Getter0(KProperty0<V> property, KFunction<V> function) { super(property, function); }
    @Override public V invoke() { return getProperty().get(); }
}

final class Setter0<V> extends Accessor<Unit, V, KMutableProperty0<V>> implements KMutableProperty0.Setter<V> {
    Setter0(KMutableProperty0<V> property, KFunction<Unit> function) { super(property, function); }
    @Override public Unit invoke(V value) { getProperty().set(value); return Unit.INSTANCE; }
}

final class Getter2<T, E, V> extends Accessor<V, V, KProperty2<T, E, V>> implements KProperty2.Getter<T, E, V> {
    Getter2(KProperty2<T, E, V> property, KFunction<V> function) { super(property, function); }
    @Override public V invoke(T receiver, E extension) { return getProperty().get(receiver, extension); }
}

final class Setter2<T, E, V> extends Accessor<Unit, V, KMutableProperty2<T, E, V>> implements KMutableProperty2.Setter<T, E, V> {
    Setter2(KMutableProperty2<T, E, V> property, KFunction<Unit> function) { super(property, function); }
    @Override public Unit invoke(T receiver, E extension, V value) { getProperty().set(receiver, extension, value); return Unit.INSTANCE; }
}
