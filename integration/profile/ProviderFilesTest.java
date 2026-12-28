package perf;

import io.heapy.reflekt.index.IndexKt;
import io.heapy.reflekt.index.ReflektDirectory;
import io.heapy.reflekt.index.ReflektIndex;
import java.util.Map;
import java.util.ServiceLoader;
import kotlin.Lazy;
import kotlin.LazyKt;

/** Exercise the observer outside timed forks against the same generated consumer as the JVM suite. */
public final class ProviderFilesTest {
    private static final class Legacy {
        final Lazy<?> complete = LazyKt.lazy(Object::new);
        final Map<?, ?> files = Map.of("module", Map.of(1, new Object()));
    }

    private static void expect(int expected, int actual) {
        if (expected != actual) throw new AssertionError("Expected " + expected + " open files, found " + actual);
    }

    public static void main(String[] args) throws Exception {
        int total = 0;
        for (ReflektIndex index : ServiceLoader.load(ReflektIndex.class)) {
            total += ((ReflektDirectory) index).getSize();
        }
        if (total < 3) throw new AssertionError("Missing linked consumer directories");
        String owner = IndexKt.class.getName();
        expect(0, ProviderFiles.opened("none", total));
        expect(0, ProviderFiles.opened(owner, total));
        var lookup = IndexKt.getLookup();
        if (lookup.find("demo.Aa") == null) throw new AssertionError("Missing Aa");
        expect(1, ProviderFiles.opened(owner, total));
        if (lookup.find("demo.BB") == null) throw new AssertionError("Missing BB");
        expect(2, ProviderFiles.opened(owner, total));
        lookup.getAll();
        expect(total, ProviderFiles.opened(owner, total));

        var legacy = new Legacy();
        expect(1, ProviderFiles.count(legacy, total));
        if (legacy.complete.isInitialized()) throw new AssertionError("Observer initialized the legacy catalog");
        legacy.complete.getValue();
        expect(total, ProviderFiles.count(legacy, total));
    }
}
