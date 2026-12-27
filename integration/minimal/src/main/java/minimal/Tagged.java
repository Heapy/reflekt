package minimal;

import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

public final class Tagged {
    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(Tags.class)
    public @interface Tag { String value(); }

    @Retention(RetentionPolicy.RUNTIME)
    public @interface Tags { Tag[] value(); }

    @Tag("a") @Tag("b")
    public void run(@Tag("first") @Tag("second") String value) {}
}
