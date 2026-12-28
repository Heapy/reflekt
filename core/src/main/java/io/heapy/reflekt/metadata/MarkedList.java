package io.heapy.reflekt.metadata;

import java.lang.annotation.Annotation;
import java.util.AbstractList;
import java.util.List;
import kotlin.reflect.KAnnotatedElement;

// TypeReference.equals requires another TypeReference. Its argument list compares structurally,
// leaving declaration annotations independent from type equality and hashing.
final class MarkedList<T> extends AbstractList<T> implements KAnnotatedElement {
    private final List<T> values;
    private final List<Annotation> annotations;

    MarkedList(List<T> values, List<Annotation> annotations) {
        this.values = values;
        this.annotations = annotations;
    }

    @Override public T get(int index) { return values.get(index); }
    @Override public int size() { return values.size(); }
    @Override public List<Annotation> getAnnotations() { return annotations; }
}
