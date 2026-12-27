package io.heapy.reflekt.metadata;

import kotlin.jvm.internal.MutablePropertyReference1Impl;
import kotlin.jvm.internal.MutablePropertyReference2Impl;
import kotlin.jvm.internal.PropertyReference2Impl;

// The stdlib implementations use kotlin-reflect for get/set. Forward to an installed typed
// handle while exposing the subclass owner and JVM signature for equality and lookup.
final class InheritedVariable extends MutablePropertyReference1Impl {
    private final MutablePropertyReference1Impl source;
    InheritedVariable(Class<?> owner, MutablePropertyReference1Impl source) {
        super(owner, source.getName(), source.getSignature(), 0);
        this.source = source;
    }
    @Override public Object get(Object instance) { return source.get(instance); }
    @Override public void set(Object instance, Object value) { source.set(instance, value); }
}

final class InheritedExtension extends PropertyReference2Impl {
    private final PropertyReference2Impl source;
    InheritedExtension(Class<?> owner, PropertyReference2Impl source) {
        super(owner, source.getName(), source.getSignature(), 0);
        this.source = source;
    }
    @Override public Object get(Object instance, Object receiver) { return source.get(instance, receiver); }
}

final class InheritedMutableExtension extends MutablePropertyReference2Impl {
    private final MutablePropertyReference2Impl source;
    InheritedMutableExtension(Class<?> owner, MutablePropertyReference2Impl source) {
        super(owner, source.getName(), source.getSignature(), 0);
        this.source = source;
    }
    @Override public Object get(Object instance, Object receiver) { return source.get(instance, receiver); }
    @Override public void set(Object instance, Object receiver, Object value) { source.set(instance, receiver, value); }
}
