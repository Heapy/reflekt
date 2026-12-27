package cases;

import kotlin.reflect.KCallable;

final class ArrayCaller {
    // Java passes the original array. A Kotlin spread would make a copy.
    static Object call(KCallable<?> target, Object[] arguments) {
        return target.call(arguments);
    }
}
