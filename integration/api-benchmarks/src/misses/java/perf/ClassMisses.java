package perf;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class ClassMisses {
    private Class<?> foreign = AtomicBoolean.class;
    private Class<?> local = Unindexed.class;

    @Benchmark public int jdk() { return MissesKt.constructorCount(foreign); }
    @Benchmark public int kotlin() { return MissesKt.constructorCount(local); }

    @Setup
    public void setup() {
        if (jdk() != 2 || kotlin() != 1) throw new AssertionError("Unexpected constructor count");
    }

    // Check each receiver separately so removing the fallback provider must break both calls.
    public static void main(String[] args) throws ReflectiveOperationException {
        ClassMisses probe = new ClassMisses();
        boolean jdk = args[1].equals("jdk");
        Class<?> type = jdk ? probe.foreign : probe.local;
        if (args[0].startsWith("reflekt")) {
            Object entry = Class.forName("io.heapy.reflekt.index.IndexKt")
                .getMethod("indexedEntry", kotlin.reflect.KClass.class)
                .invoke(null, kotlin.jvm.JvmClassMappingKt.getKotlinClass(type));
            if (entry != null) throw new AssertionError("Unexpected index entry for " + type);
        }
        if (jdk ? probe.jdk() != 2 : probe.kotlin() != 1) throw new AssertionError(type);
        System.out.println(ApiKt.mirror(type).getClass().getName());
    }
}
