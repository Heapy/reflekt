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
    private Class<?> platformType = java.sql.Timestamp.class;

    @Benchmark public int jdk() { return MissesKt.constructorCount(foreign); }
    @Benchmark public int kotlin() { return MissesKt.constructorCount(local); }

    @Benchmark public int platform() { return MissesKt.constructorCount(platformType); }

    @Setup
    public void setup() {
        if (foreign.getClassLoader() != null || platformType.getClassLoader() != ClassLoader.getPlatformClassLoader()
                || local.getClassLoader() != ClassMisses.class.getClassLoader()) throw new AssertionError("Wrong class loader");
        if (jdk() != 2 || kotlin() != 1 || platform() != 2) throw new AssertionError("Unexpected constructor count");
    }

    // Check each receiver separately so removing the fallback provider must break all three calls.
    public static void main(String[] args) throws ReflectiveOperationException {
        ClassMisses probe = new ClassMisses();
        Class<?> type = switch (args[1]) {
            case "jdk" -> probe.foreign;
            case "kotlin" -> probe.local;
            case "platform" -> probe.platformType;
            default -> throw new AssertionError(args[1]);
        };
        if (args[0].startsWith("reflekt")) {
            kotlin.reflect.KClass<?> key = kotlin.jvm.JvmClassMappingKt.getKotlinClass(type);
            Object entry;
            if (args.length == 3 && args[2].equals("b3")) {
                Object lookup = Class.forName("io.heapy.reflekt.IndexKt").getMethod("getLookup").invoke(null);
                entry = lookup.getClass().getMethod("entry", kotlin.reflect.KClass.class).invoke(lookup, key);
            } else {
                entry = Class.forName("io.heapy.reflekt.index.IndexKt")
                    .getMethod("indexedEntry", kotlin.reflect.KClass.class).invoke(null, key);
            }
            if (entry != null) throw new AssertionError("Unexpected index entry for " + type);
        }
        int count = type == probe.local ? probe.kotlin() : type == probe.foreign ? probe.jdk() : probe.platform();
        if (count != (type == probe.local ? 1 : 2)) throw new AssertionError(type);
        System.out.println(ApiKt.mirror(type).getClass().getName());
    }
}
