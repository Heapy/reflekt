package external;

import java.util.List;
import java.util.Map;

@SuppressWarnings("rawtypes")
public class RawParent<T> {
    public static class Erased extends RawParent {}
    public static class GenericRaw<X> extends RawParent implements java.util.function.Supplier<X> {
        public X get() { return null; }
    }
    public static class Relay<X> extends RawParent<X> {}
    public static class Indirect extends Relay {}
    public static class Explicit extends RawParent<Object> {}
    public static class Supplied extends RawParent<Series> {}
    public static class Series<R extends Comparable<R>> {}
    public static class Pair<A extends List<String>, B extends Map<A, ?>> {}

    public List raw(List value) { return value; }
    public Class token(Class value) { return value; }
    public Map table(Map value) { return value; }
    public Series series(Series value) { return value; }
    public Series[] seriesArray(Series[] value) { return value; }
    public T echo(T value) { return value; }
    public Pair pair(Pair value) { return value; }
    public List<?> stars(List<?> value) { return value; }
    public List<String> names(List<String> value) { return value; }
    public List<T[]> nested(List<T[]> value) { return value; }
    public <N extends Number> N number(N value) { return value; }
    public String[] texts(String[] value) { return value; }
    public <N extends Number> N[] numbers(N[] value) { return value; }
    public T[] items(T[] value) { return value; }
}
