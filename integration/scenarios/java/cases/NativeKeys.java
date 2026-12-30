package cases;

import java.util.List;
import java.util.Map;
import kotlin.jvm.internal.CallableReference;
import kotlin.jvm.internal.ClassReference;
import kotlin.jvm.internal.Reflection;
import kotlin.reflect.KCallable;
import kotlin.reflect.KParameter;

// Read and consume real parameter keys outside the compiler pass.
final class NativeKeys {
    static KCallable<?> mirror(KCallable<?> literal) {
        if (Reflection.getOrCreateKotlinClass(Object.class) instanceof ClassReference) return null;
        KCallable<?> mirror = ((CallableReference) literal).compute();
        if (mirror == literal) throw new AssertionError(literal.getName());
        return mirror;
    }

    static List<KParameter> parameters(KCallable<?> target) { return target.getParameters(); }
    static Object invoke(KCallable<?> target, Map<KParameter, ?> args) { return target.callBy(args); }
}
