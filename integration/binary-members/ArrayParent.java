package external;

import java.util.Iterator;
import java.util.List;
import shared.KotlinArrays;

public class ArrayParent<T> extends KotlinArrays<T> {
    public String[] fixed(String[] items) { return items; }
    public int[][] primitives(int[][] items) { return items; }
    public String[] spread(String... items) { return items; }
    public T[][] matrix(T[][] items) { return items; }
    public <E> List<E[]> nested(List<E[]> items) { return items; }
    public List<? extends T[]> projected(List<? extends T[]> items) { return items; }
    public Comparable<? super T> consume(Comparable<? super T> item) { return item; }
    public Iterable<? extends T> elements(Iterable<? extends T> items) { return items; }
    public Iterator<? extends T> cursor(Iterator<? extends T> items) { return items; }
    public List<? extends Comparable<? super T>> ordered(List<? extends Comparable<? super T>> items) { return items; }
    public <E extends Comparable<? super E>> E bounded(E item) { return item; }
}
