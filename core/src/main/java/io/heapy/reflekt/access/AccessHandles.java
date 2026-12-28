package io.heapy.reflekt.access;

import io.heapy.reflekt.invocation.GeneratedFunction;
import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import kotlin.Unit;
import kotlin.jvm.internal.CallableReference;
import kotlin.jvm.internal.FunctionReference;
import kotlin.jvm.internal.PropertyReference;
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
class CheckedProperty extends PropertyReference {
    final CheckedFunction reader;
    final CheckedFunction writer;

    CheckedProperty(GeneratedFunction read, GeneratedFunction write) {
        reader = new CheckedFunction(read, new AccessGrant(null, read.getModifierBits()));
        writer = write == null ? null : new CheckedFunction(write, reader.grant);
    }

    final GeneratedFunction getTarget() { return reader.declaration; }
    final KFunction<Unit> getCheckedWriter() { return AccessPolicyKt.unitResult(writer); }

    // User-supplied properties can have no JVM declaration. A real declaration can itself
    // have a null receiver, which differs from the NO_RECEIVER sentinel.
    private CallableReference source() {
        KCallable<?> key = getTarget().reference;
        return key instanceof CallableReference ? (CallableReference) key : null;
    }

    @Override public KDeclarationContainer getOwner() {
        CallableReference source = source();
        return source == null ? null : source.getOwner();
    }
    @Override public String getSignature() {
        CallableReference source = source();
        return source == null ? null : source.getSignature();
    }
    @Override public Object getBoundReceiver() {
        CallableReference source = source();
        return source == null ? NO_RECEIVER : source.getBoundReceiver();
    }
    @Override public Object[] getBoundContextArguments() { return AccessPolicyKt.boundContexts(source()); }
    @Override protected KCallable<?> computeReflected() {
        CallableReference source = source();
        KCallable<?> reflected = source == null ? null : source.compute();
        return reflected == null ? this : reflected;
    }

    @Override public String getName() { return getTarget().getName(); }
    @Override public boolean equals(Object other) { return reader.equals(other); }
    @Override public int hashCode() { return reader.hashCode(); }
    @Override public boolean isConst() { return getTarget().isConst(); }
    @Override public boolean isLateinit() { return getTarget().isLateinit(); }
    @Override public boolean isFinal() { return getTarget().isFinal(); }
    @Override public boolean isAbstract() { return getTarget().isAbstract(); }
    @Override public boolean isOpen() { return getTarget().isOpen(); }
    @Override public boolean isSuspend() { return getTarget().isSuspend(); }
    @Override public KVisibility getVisibility() { return getTarget().getVisibility(); }
    @Override public KType getReturnType() { return getTarget().getReturnType(); }
    @Override public List<Annotation> getAnnotations() { return getTarget().getAnnotations(); }
    @Override public List<KParameter> getParameters() { return getTarget().getParameters(); }
    @Override public List<KTypeParameter> getTypeParameters() { return getTarget().getTypeParameters(); }
    @Override public KDeclarationContainer getContainer() { return getTarget().getContainer(); }
    @Override public KClass<?> getCompanionExtensionClass() { return getTarget().getCompanionExtensionClass(); }

    @Override public Object call(Object... args) { return reader.dispatch(args, null); }
    @Override public Object callBy(Map args) { return reader.dispatchPropertyBy(args); }
    @Override public KProperty.Getter<Object> getGetter() { return AccessPolicyKt.readProperty(this, reader); }
}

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
