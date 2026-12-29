package external;

import java.util.List;

public class JavaBounds<T> {
    public <R extends T> R same(R item) { return item; }
    public <R extends List<T>> R many(R item) { return item; }
    public <R extends Comparable<? super T>> R compare(R item) { return item; }
    public <R extends Comparable<? super R>> R recursive(R item) { return item; }
    public T plain(T item) { return item; }
}
