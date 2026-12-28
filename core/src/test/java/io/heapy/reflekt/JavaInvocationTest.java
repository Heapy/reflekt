package io.heapy.reflekt;

import io.heapy.reflekt.access.AccessPolicyKt;
import io.heapy.reflekt.selection.MemberResolverKt;
import kotlin.reflect.KFunction;
import kotlin.reflect.KProperty1;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Java callers execute the JVM methods directly, without Kotlin call-site inlining. */
public class JavaInvocationTest {
    private static <T> T rejecting(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
            (proxy, method, args) -> { throw new AssertionError("Unexpected call to " + method); }));
    }

    @Test void nullAccessorArgumentsFailBeforeConsultingTheTarget() {
        KProperty1<?, ?> property = rejecting(KProperty1.class);
        KFunction<?> function = rejecting(KFunction.class);
        var getter = AccessPolicyKt.readMember(property, function);
        assertThrows(NullPointerException.class, () -> getter.callBy(null));
        assertThrows(NullPointerException.class, () -> getter.call((Object[]) null));
    }

    @Test void duplicateNamesRemainAmbiguousAfterFurtherOverloads() {
        var selected = new ArrayList<String>();
        var map = MemberResolverKt.uniqueNames(
            List.of("read()", "read(Int)", "other()", "read(Long)"),
            signature -> signature.substring(0, signature.indexOf('(')),
            signature -> { selected.add(signature); return signature; }
        );
        assertTrue(map.containsKey("read"));
        assertNull(map.get("read"));
        assertEquals("other()", map.get("other"));
        assertEquals(List.of("read()", "other()"), selected);
    }
}
