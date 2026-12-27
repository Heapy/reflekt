package io.heapy.reflekt.access;

import kotlin.Unit;
import kotlin.reflect.*;

final class Getter<V> extends Accessor<V, V, KProperty<V>> implements KProperty.Getter<V> {
    Getter(KProperty<V> property, KFunction<V> function) { super(property, function); }
}

final class Setter<V> extends Accessor<Unit, V, KMutableProperty<V>> implements KMutableProperty.Setter<V> {
    Setter(KMutableProperty<V> property, KFunction<Unit> function) { super(property, function); }
}

final class Getter1<T, V> extends Accessor<V, V, KProperty1<T, V>> implements KProperty1.Getter<T, V> {
    Getter1(KProperty1<T, V> property, KFunction<V> function) { super(property, function); }
    @Override public V invoke(T receiver) { return getProperty().get(receiver); }
}

final class Setter1<T, V> extends Accessor<Unit, V, KMutableProperty1<T, V>> implements KMutableProperty1.Setter<T, V> {
    Setter1(KMutableProperty1<T, V> property, KFunction<Unit> function) { super(property, function); }
    @Override public Unit invoke(T receiver, V value) { getProperty().set(receiver, value); return Unit.INSTANCE; }
}
