package io.heapy.reflekt;

import io.heapy.reflekt.invocation.SharedReferencesKt;
import io.heapy.reflekt.selection.MemberResolverKt;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Java callers execute the JVM methods directly, without Kotlin call-site inlining. */
public class JavaInvocationTest {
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

    @Test void inheritedAnyMethodSeparatesReceiverChecksFromTargetFailures() {
        assertEquals("value", SharedReferencesKt.invokeAny("value", Object::toString));
        assertThrows(NullPointerException.class, () -> SharedReferencesKt.invokeAny(null, receiver -> "unused"));
        var failure = new IllegalStateException("entered target");
        var target = assertThrows(InvocationTargetException.class,
            () -> SharedReferencesKt.invokeAny("value", receiver -> { throw failure; }));
        assertSame(failure, target.getCause());
    }
}
