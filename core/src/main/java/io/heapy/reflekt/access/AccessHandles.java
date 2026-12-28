package io.heapy.reflekt.access;

import io.heapy.reflekt.invocation.GeneratedFunction;
import kotlin.jvm.internal.FunctionReference;
import kotlin.reflect.*;

// compute() supplies Full's declaration identity. Reflective operations keep the handle's grant.
final class FunctionHandle extends FunctionReference implements CheckedCalls {
    final CheckedFunction reader;
    private final FunctionReference reference;

    FunctionHandle(CheckedFunction reader, FunctionReference reference) {
        super(reference.getArity());
        this.reader = reader;
        this.reference = reference;
    }

    @Override public KDeclarationContainer getOwner() { return reference.getOwner(); }
    @Override public String getName() { return reference.getName(); }
    @Override public String getSignature() { return reference.getSignature(); }
    @Override public Object getBoundReceiver() { return reference.getBoundReceiver(); }
    @Override public Object[] getBoundContextArguments() { return AccessPolicyKt.boundContexts(reference); }
    @Override protected KCallable<?> computeReflected() { return reference.compute(); }
    @Override protected KFunction<?> getReflected() { return reader; }
    @Override public boolean equals(Object other) { return reader.equals(other); }
    @Override public int hashCode() { return reference.hashCode(); }
}

// PropertyReference and its JVM arity interfaces expose raw callBy(Map).
// Keep the erased types at the Java interoperability boundary.
final class CheckedContextVariable extends CheckedProperty implements KMutableProperty {
    CheckedContextVariable(GeneratedFunction read, GeneratedFunction write) { super(read, write); }
    @Override public KMutableProperty.Setter<?> getSetter() {
        return new io.heapy.reflekt.access.Setter<>((KMutableProperty<?>) this, getCheckedWriter());
    }
}

class CheckedUnaryProperty extends CheckedProperty implements KProperty1 {
    CheckedUnaryProperty(GeneratedFunction read, GeneratedFunction write) { super(read, write); }
    @Override public Object invoke(Object receiver) { return get(receiver); }
    @Override public Object get(Object receiver) { return reader.call(receiver); }
    @Override public KProperty1.Getter<?, Object> getGetter() {
        return AccessPolicyKt.readMember((KProperty1<?, ?>) this, reader);
    }
    @Override public Object getDelegate(Object receiver) {
        return AccessPolicyKt.readDelegate(getTarget(), receiver, reader.grant);
    }
}

final class CheckedUnaryVariable extends CheckedUnaryProperty implements KMutableProperty1 {
    CheckedUnaryVariable(GeneratedFunction read, GeneratedFunction write) { super(read, write); }
    @Override public KMutableProperty1.Setter<?, ?> getSetter() {
        return AccessPolicyKt.writeMember((KMutableProperty1<?, ?>) this, getCheckedWriter());
    }
    @Override public void set(Object receiver, Object value) { getCheckedWriter().call(receiver, value); }
}
