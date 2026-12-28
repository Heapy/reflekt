package minimal;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

public final class Tagged {
    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(Tags.class)
    public @interface Tag { String value(); }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Tags { Tag[] value(); }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.PARAMETER)
    public @interface SetterMark { String value(); }

    @Tag("a") @Tag("b")
    public void run(@Tag("first") @Tag("second") String value) {}
}
