import com.sun.management.ThreadMXBean;
import io.heapy.reflekt.index.IndexSink;
import io.heapy.reflekt.index.ReflektDirectory;
import io.heapy.reflekt.index.ReflektIndex;
import io.heapy.reflekt.contract.IndexFormat;
import io.heapy.reflekt.index.Lookup;
import io.heapy.reflekt.index.TypeEntry;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import javax.tools.ToolProvider;
import kotlin.Unit;
import kotlin.jvm.internal.Reflection;
import kotlin.reflect.KClass;

/**
 * Run against each revision on the same JDK 17 with its core jar and the same stdlib.
 * java -XX:TieredStopAtLevel=1 -Xmx512m -cp "$CORE:$STDLIB" integration/diagnostics/PublicationProbe.java
 * Measures registration on a fresh Lookup after class loading, not JVM startup or retained heap.
 */
public final class PublicationProbe {
    private static final ThreadMXBean BEAN = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final long THREAD = Thread.currentThread().getId();
    private static volatile Object sink;
    private final List<ReflektIndex> directories = new ArrayList<>();
    private final KClass<?>[] keys;

    private PublicationProbe(int count, ClassLoader loader) throws ClassNotFoundException {
        keys = new KClass<?>[count];
        var files = new ReflektIndex[count];
        for (int i = 0; i < count; i++) {
            var key = Reflection.getOrCreateKotlinClass(loader.loadClass("Group" + (i / 100) + "$Token" + (i % 100)));
            keys[i] = key;
            files[i] = new ReflektIndex() {
                public int formatVersion() { return IndexFormat.VERSION; }
                public void register(IndexSink target) {
                    target.addType(key, "", "", null, 0, null, builder -> Unit.INSTANCE);
                }
            };
        }
        // Mirror the Gradle linker's directory bound. Provider objects and name switches
        // are prepared ahead of measurement to isolate the runtime's publication cost.
        for (int first = 0; first < count; first += 256) {
            final int start = first, size = Math.min(256, count - start);
            var positions = new HashMap<String, Integer>();
            for (int i = 0; i < size; i++) positions.put(keys[start + i].getQualifiedName(), i);
            directories.add(new ReflektDirectory(size) {
                public int formatVersion() { return IndexFormat.VERSION; }
                public ReflektIndex provider(int position) { return files[start + position]; }
                public int file(String name) { return positions.getOrDefault(name, -1); }
            });
        }
    }

    private long measure(boolean partial, boolean hits) {
        var index = new Lookup(directories);
        TypeEntry first = partial ? index.entry(keys[0]) : null;
        if (hits && !partial) sink = index.getAll();
        long start = BEAN.getThreadAllocatedBytes(THREAD);
        if (hits) {
            for (int i = 0; i < 2048; i++) sink = index.entry(keys[0]);
        } else {
            sink = index.getAll();
        }
        long bytes = BEAN.getThreadAllocatedBytes(THREAD) - start;
        var entries = index.getAll().getTypes();
        if (entries.size() != keys.length || (partial && first != entries.get(keys[0]))
                || (hits && sink != entries.get(keys[0])) || (!hits && sink != index.getAll())) {
            throw new AssertionError("Inconsistent publication");
        }
        return bytes;
    }

    private void sample(boolean partial, boolean hits) {
        measure(partial, hits);
        var results = new long[3];
        for (int i = 0; i < results.length; i++) results[i] = measure(partial, hits);
        System.out.printf("%5d types, partial=%s  %s  bytes=%s%n", keys.length,
                partial, hits ? "2048 hits" : "discovery", Arrays.toString(results));
        for (long bytes : results) {
            if (hits ? bytes != 0 : bytes <= 0) throw new AssertionError("Unexpected allocation count");
        }
    }

    private static void compileTokens(Path dir) throws IOException {
        var sources = new ArrayList<>(List.of("-g:none", "-proc:none"));
        for (int i = 0; i < 100; i++) {
            var code = new StringBuilder("class Group" + i + " {\n");
            for (int j = 0; j < 100; j++) code.append("static class Token").append(j).append(" {}\n");
            var file = dir.resolve("Group" + i + ".java");
            Files.writeString(file, code.append("}\n"));
            sources.add(file.toString());
        }
        if (ToolProvider.getSystemJavaCompiler().run(null, null, null, sources.toArray(String[]::new)) != 0) {
            throw new AssertionError("Token compilation failed");
        }
    }

    public static void main(String[] args) throws Exception {
        if (!BEAN.isThreadAllocatedMemoryEnabled()) BEAN.setThreadAllocatedMemoryEnabled(true);
        var dir = Files.createTempDirectory("reflekt-index-probe");
        try (var loader = new URLClassLoader(new URL[] { dir.toUri().toURL() }, null)) {
            compileTokens(dir);
            for (int count : new int[] {500, 10_000}) {
                var probe = new PublicationProbe(count, loader);
                for (boolean partial : new boolean[] {false, true}) {
                    probe.sample(partial, false);
                    probe.sample(partial, true);
                }
            }
        } finally {
            try (var paths = Files.walk(dir)) {
                for (var file : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
    }
}
