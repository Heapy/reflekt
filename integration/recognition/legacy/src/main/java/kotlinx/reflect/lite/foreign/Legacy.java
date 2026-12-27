package kotlinx.reflect.lite.foreign;

interface Extension {
    default String inheritedApi() {
        return "inherited";
    }
}

public enum Legacy implements Extension {
    EXAMPLE;

    public static String staticApi() {
        return "custom";
    }

    public static String valueOf(int value) {
        return "overload" + value;
    }
}
