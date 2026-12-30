package cases;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

// Observe this JVM's method order outside the plugin, in both consumer processes.
final class MemberOrder {
    static List<String> names(Class<?> owner) {
        return Arrays.stream(owner.getDeclaredMethods()).map(Method::getName).toList();
    }
}
