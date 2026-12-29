package io.heapy.reflekt.metadata;

import java.lang.annotation.Annotation;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import kotlin.reflect.KAnnotatedElement;

// TypeReference.equals requires another TypeReference. Its argument list compares structurally,
// leaving declaration annotations independent from type equality and hashing.
final class MarkedList<T> extends AbstractList<T> implements KAnnotatedElement {
    private final List<T> values;
    private final List<Annotation> annotations;
    private final int[] redundant;

    MarkedList(List<T> values, List<Annotation> annotations) {
        this(values, annotations, values instanceof MarkedList<?> marked ? marked.redundant : null);
    }

    MarkedList(List<T> values, List<Annotation> annotations, int[] redundant) {
        this.values = values;
        this.annotations = annotations;
        this.redundant = redundant;
    }

    boolean redundant(int index) {
        return redundant != null && Arrays.binarySearch(redundant, index) >= 0;
    }

    MarkedList<T> rebind(List<T> arguments) {
        return new MarkedList<>(arguments, annotations, redundant);
    }

    @Override public T get(int index) { return values.get(index); }
    @Override public int size() { return values.size(); }
    @Override public List<Annotation> getAnnotations() { return annotations; }
}
