package frozen;

public class LocalBounded<N extends Number> extends RelayParent<N> {
    @SuppressWarnings("rawtypes")
    public static class Erased extends LocalBounded {}
}
