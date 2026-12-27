package io.heapy.reflekt.lite;

import kotlinx.reflect.lite.KCallable;

final class JavaCaller {
    static Object call(KCallable<?> target, Object[] arguments) {
        return target.call(arguments);
    }
}
