import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

public final class EnumReentry {
    @Retention(RetentionPolicy.RUNTIME)
    @interface Marker { Mode value(); }

    @Marker(Mode.A) static final class Host {}
    @Marker(Mode.A) static final class Control {}

    enum Mode {
        A;
        Mode() { read(Host.class); }
    }

    static void read(Class<?> type) {
        try {
            System.out.println(type.getSimpleName() + " = " + type.getAnnotation(Marker.class).value());
        } catch (EnumConstantNotPresentException failure) {
            System.out.println(type.getSimpleName() + " = " + failure);
        }
    }

    public static void main(String[] args) {
        System.out.println("Initialized " + Mode.A);
        read(Host.class);
        read(Control.class);
    }
}
