package external;

import java.util.Iterator;
import java.util.List;
import shared.KotlinArrays;

public class ArrayParent<T> extends KotlinArrays<T> {
    public static class Text extends KotlinArrays<String> {}
    public static class Nested<U> extends KotlinArrays<List<U>> {}
    @SuppressWarnings("rawtypes") public static class RawKotlin extends KotlinArrays {}
    @SuppressWarnings("rawtypes") public static class RawRelay extends ArrayParent {}

    public T argument(T input) { return input; }
    public <E extends Comparable<? super E>> T[] probe(E tag, T[] items) { return items; }
    public Integer boxed(Integer input) { return input; }
    public <E extends Integer> E constrained(E input) { return input; }
    public int primitive(int input) { return input; }
    public String[] fixed(String[] items) { return items; }
    public int[][] primitives(int[][] items) { return items; }
    public String[] spread(String... items) { return items; }
    public T[][] matrix(T[][] items) { return items; }
    public String describe(T[] items) { return java.util.Arrays.deepToString(items); }
    public <E> List<E[]> nested(List<E[]> items) { return items; }
    public List<? extends T[]> projected(List<? extends T[]> items) { return items; }
    public Comparable<? super T> consume(Comparable<? super T> item) { return item; }
    public Iterable<? extends T> elements(Iterable<? extends T> items) { return items; }
    public Iterator<? extends T> cursor(Iterator<? extends T> items) { return items; }
    public List<? extends Comparable<? super T>> ordered(List<? extends Comparable<? super T>> items) { return items; }
    public <E extends Comparable<? super E>> E bounded(E item) { return item; }
}
