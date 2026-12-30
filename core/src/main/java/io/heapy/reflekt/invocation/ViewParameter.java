package io.heapy.reflekt.invocation;

import java.lang.annotation.Annotation;
import java.util.List;
import kotlin.jvm.internal.CallableReference;
import kotlin.jvm.internal.Intrinsics;
import kotlin.reflect.KParameter;
import kotlin.reflect.KType;

// A bound function and a property getter each have their own callBy key space.
final class ViewParameter implements KParameter {
    final KParameter original;
    private final Object owner;
    private final int index;

    ViewParameter(KParameter original, Object owner, int index) {
        this.original = original;
        this.owner = owner;
        this.index = index;
    }

    @Override public int getIndex() { return index; }
    @Override public String getName() { return original.getName(); }
    @Override public KType getType() { return original.getType(); }
    @Override public Kind getKind() { return original.getKind(); }
    @Override public boolean isOptional() { return original.isOptional(); }
    @Override public boolean isVararg() { return original.isVararg(); }
    @Override public List<Annotation> getAnnotations() {
        if (owner != CallableReference.NO_RECEIVER && original instanceof ParameterMetadata slot)
            return slot.boundAnnotations();
        return original.getAnnotations();
    }

    @Override public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ViewParameter)) return false;
        ViewParameter key = (ViewParameter) other;
        return original.equals(key.original) && Intrinsics.areEqual(owner, key.owner);
    }

    // Hashing an argument map never enters a user's receiver.
    @Override public int hashCode() { return original.hashCode(); }
    @Override public String toString() { return original.toString(); }
}
