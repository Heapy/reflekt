package frozen;

import external.RawParent;

@SuppressWarnings("rawtypes")
public class LocalRaw extends RawParent {
    public static class Explicit extends RawParent<Object> {}
}
