package foreign;

// CLASS retention and a failing initializer distinguish a token from an annotation instance.
@interface Marker {
    Object INIT = Foreign.fail();
}

class Base {}
class Middle extends Base {}

@Marker
public final class Foreign extends Middle {
    public static Class<? extends java.lang.annotation.Annotation> marker() { return Marker.class; }
    public static Class<?> base() { return Base.class; }
    static Object fail() { throw new AssertionError("Initialized the marker"); }
}
