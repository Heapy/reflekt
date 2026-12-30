package io.heapy.reflekt.invocation;

import java.util.List;
import kotlin.jvm.internal.KTypeParameterBase;
import kotlin.jvm.internal.TypeParameterReference;
import kotlin.reflect.KClass;
import kotlin.reflect.KType;
import kotlin.reflect.KTypeParameter;
import kotlin.reflect.KVariance;

// Native typeOf<T>() compares the stdlib's parameter base by container and name.
// Keep that identity in both directions. A delegating KType would break equality.
final class DescriptorParameter extends KTypeParameterBase {
    private final KTypeParameter source;
    private volatile boolean resolved;

    static KTypeParameter deferred(KTypeParameter parameter) {
        if (parameter instanceof TypeParameterReference base && base.getContainer$kotlin_stdlib() instanceof KClass<?> owner
                && DescriptorVariables.Companion.hasHeaders(base))
            return new DescriptorParameter(owner, parameter);
        return parameter;
    }

    private DescriptorParameter(KClass<?> owner, KTypeParameter source) {
        super(owner);
        this.source = source;
    }

    void prepare() {
        if (resolved) return;
        DescriptorVariables.Companion.readBoundHeaders(source);
        resolved = true;
    }

    @Override public String getName() { prepare(); return source.getName(); }
    @Override public KVariance getVariance() { prepare(); return source.getVariance(); }
    @Override public boolean isReified() { prepare(); return source.isReified(); }
    @Override public List<KType> getUpperBounds() { prepare(); return source.getUpperBounds(); }
    @Override public boolean equals(Object other) { return this == other || super.equals(other); }
    @Override public int hashCode() { return super.hashCode(); }
}
