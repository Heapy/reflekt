package external;

import java.util.List;

public final class Suppliers {
    public interface Bulk<T> {
        T item();
        List<? extends T> batch();
        T[] cells();
        <K extends Comparable<? super K>> T lookup(K key);
    }

    public interface Select<T extends CharSequence> {
        T item();
        List<? extends T> batch();
        T[] cells();
        <K extends Comparable<? super K>> T lookup(K key);
    }
}
