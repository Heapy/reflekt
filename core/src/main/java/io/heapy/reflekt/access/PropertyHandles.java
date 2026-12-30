package io.heapy.reflekt.access;

import io.heapy.reflekt.invocation.DeferredAnnotations;
import io.heapy.reflekt.invocation.BoundFunction;
import io.heapy.reflekt.invocation.GeneratedFunction;
import io.heapy.reflekt.invocation.IndexedInvoker;
import io.heapy.reflekt.invocation.ParameterKeys;
import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import kotlin.Lazy;
import kotlin.Unit;
import kotlin.jvm.internal.Intrinsics;
import kotlin.reflect.*;

// Property shapes share one owner, one set of parameter keys and the declaration's invocation path.
abstract class Accessor<R, V, P extends KProperty<V>> implements KFunction<R>, KProperty.Accessor<V> {
    private final P property;
    private final Object dispatch;
    private volatile List<KParameter> keys;

    Accessor(P property, KFunction<?> function) {
        this.property = property;
        this.dispatch = function;
    }

    Accessor(P property, Lazy<? extends KFunction<?>> deferred) {
        this.property = property;
        this.dispatch = deferred;
    }

    // Keep the eager accessor's single dispatch slot. Only descriptor reads
    // with observable class annotations need a publication-mode lazy value.
    final KFunction<?> function() {
        if (dispatch instanceof KFunction<?> direct) return direct;
        return (KFunction<?>) ((Lazy<?>) dispatch).getValue();
    }

    @Override public final P getProperty() { return property; }
    @Override public final String getName() {
        return (this instanceof KProperty.Getter ? "<get-" : "<set-") + property.getName() + ">";
    }
    @Override public final boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof KProperty.Accessor<?> accessor)) return false;
        if (this instanceof KProperty.Getter
                ? !(other instanceof KProperty.Getter) : !(other instanceof KMutableProperty.Setter)) return false;
        // Full 2.4 only accepts its own accessors. Full 2.5 accepts the public
        // interface. Use the actual peer's rule even with a mixed stdlib.
        return property.equals(accessor.getProperty()) && (other instanceof Accessor || other.equals(this));
    }
    @Override public final int hashCode() { return property.hashCode(); }

    @Override public final List<KParameter> getParameters() {
        if (!(this instanceof KProperty.Getter)) return function().getParameters();
        List<KParameter> existing = keys;
        if (existing != null) return existing;
        // Do not run function callbacks under the publication lock.
        List<KParameter> aliases = ParameterKeys.getter(property, function().getParameters());
        synchronized (this) {
            if (keys == null) keys = aliases;
            return keys;
        }
    }

    @Override public final R callBy(Map<KParameter, ?> args) {
        Intrinsics.checkNotNullParameter(args, "args");
        Object result = ((IndexedInvoker) function()).dispatchBy(args, getParameters(), null, true);
        return AccessPolicyKt.accessorResult(this, result);
    }
    @Override public final R call(Object... args) {
        Intrinsics.checkNotNullParameter(args, "args");
        return AccessPolicyKt.accessorResult(this, function().call(args));
    }
    @Override public final List<Annotation> getAnnotations() {
        KFunction<?> function = function();
        GeneratedFunction target = AccessPolicyKt.declarationOf(function);
        if (target == null || target.isSetter()) return function.getAnnotations();
        target.prepareMethodAnnotations();
        boolean descriptor = function instanceof BoundFunction bound && bound.getDescriptorProperty();
        List<Annotation> stored = DeferredAnnotations.materialize(target.getterAnnotations, descriptor);
        return stored == null ? ((KProperty<?>) target.reference).getGetter().getAnnotations() : stored;
    }
    @Override public final boolean isInline() { return function().isInline(); }
    @Override public final boolean isExternal() { return function().isExternal(); }
    @Override public final boolean isOperator() { return function().isOperator(); }
    @Override public final boolean isInfix() { return function().isInfix(); }
    @Override public final boolean isSuspend() { return function().isSuspend(); }
    @Override public final KType getReturnType() { return function().getReturnType(); }
    @Override public final List<KTypeParameter> getTypeParameters() { return function().getTypeParameters(); }
    @Override public final KVisibility getVisibility() {
        // Full 2.5 distinguishes the discovered enum entries getter from the public callable reference.
        KFunction<?> function = function();
        if (function instanceof GeneratedFunction target && target.reference == property && target.getHasInternalGetter()) {
            return KVisibility.INTERNAL;
        }
        return function.getVisibility();
    }
    @Override public final boolean isFinal() { return function().isFinal(); }
    @Override public final boolean isOpen() { return function().isOpen(); }
    @Override public final boolean isAbstract() { return function().isAbstract(); }
    @Override public final KClass<?> getCompanionExtensionClass() { return function().getCompanionExtensionClass(); }
    @Override public final KDeclarationContainer getContainer() { return function().getContainer(); }
}

final class Getter<V> extends Accessor<V, V, KProperty<V>> implements KProperty.Getter<V> {
    Getter(KProperty<V> property, KFunction<?> function) { super(property, function); }
}

final class Setter<V> extends Accessor<Unit, V, KMutableProperty<V>> implements KMutableProperty.Setter<V> {
    Setter(KMutableProperty<V> property, KFunction<?> function) { super(property, function); }
}

final class Getter1<T, V> extends Accessor<V, V, KProperty1<T, V>> implements KProperty1.Getter<T, V> {
    Getter1(KProperty1<T, V> property, KFunction<?> function) { super(property, function); }
    Getter1(KProperty1<T, V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public V invoke(T receiver) { function(); return getProperty().get(receiver); }
}

final class Setter1<T, V> extends Accessor<Unit, V, KMutableProperty1<T, V>> implements KMutableProperty1.Setter<T, V> {
    Setter1(KMutableProperty1<T, V> property, KFunction<?> function) { super(property, function); }
    Setter1(KMutableProperty1<T, V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public Unit invoke(T receiver, V value) { function(); getProperty().set(receiver, value); return Unit.INSTANCE; }
}

final class Getter0<V> extends Accessor<V, V, KProperty0<V>> implements KProperty0.Getter<V> {
    Getter0(KProperty0<V> property, KFunction<?> function) { super(property, function); }
    Getter0(KProperty0<V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public V invoke() { function(); return getProperty().get(); }
}

final class Setter0<V> extends Accessor<Unit, V, KMutableProperty0<V>> implements KMutableProperty0.Setter<V> {
    Setter0(KMutableProperty0<V> property, KFunction<?> function) { super(property, function); }
    Setter0(KMutableProperty0<V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public Unit invoke(V value) { function(); getProperty().set(value); return Unit.INSTANCE; }
}

final class Getter2<T, E, V> extends Accessor<V, V, KProperty2<T, E, V>> implements KProperty2.Getter<T, E, V> {
    Getter2(KProperty2<T, E, V> property, KFunction<?> function) { super(property, function); }
    Getter2(KProperty2<T, E, V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public V invoke(T receiver, E extension) { function(); return getProperty().get(receiver, extension); }
}

final class Setter2<T, E, V> extends Accessor<Unit, V, KMutableProperty2<T, E, V>> implements KMutableProperty2.Setter<T, E, V> {
    Setter2(KMutableProperty2<T, E, V> property, KFunction<?> function) { super(property, function); }
    Setter2(KMutableProperty2<T, E, V> property, Lazy<? extends KFunction<?>> deferred) { super(property, deferred); }
    @Override public Unit invoke(T receiver, E extension, V value) { function(); getProperty().set(receiver, extension, value); return Unit.INSTANCE; }
}
