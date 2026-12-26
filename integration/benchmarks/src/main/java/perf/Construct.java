package perf;

import java.lang.reflect.Constructor;
import java.util.concurrent.TimeUnit;
import kotlin.jvm.functions.Function1;
import kotlin.reflect.KFunction;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 6, time = 1)
@Fork(2)
@State(Scope.Thread)
public class Construct {
    private int input = 1234;
    private Constructor<Target> java;
    private KFunction<Target> kotlinReflect;
    private KFunction<Target> generated;
    private kotlinx.reflect.lite.KFunction<Target> lite;
    private kotlinx.reflect.lite.KFunction<Target> liteAdapter;
    private Function1<Integer, Target> factory;

    @Setup
    public void setup() throws Exception {
        java = Target.class.getConstructor(int.class);
        kotlinReflect = kotlin.jvm.JvmClassMappingKt.getKotlinClass(Target.class).getConstructors().iterator().next();
        lite = kotlinx.reflect.lite.jvm.JvmClassMappingKt.getLiteKClass(Target.class).getConstructors().iterator().next();
        liteAdapter = TargetKt.liteAdapter();
        generated = TargetKt.adapter();
        factory = TargetKt.factory();
        for (var result : new Target[]{direct(), javaReflection(), kotlinReflection(), reflectLite(), indexedLite(), adapter(), typed()}) {
            if (result.getNumber() != input) throw new AssertionError();
        }
    }

    @Benchmark public Target direct() { return new Target(input); }
    @Benchmark public Target javaReflection() throws Exception { return java.newInstance(input); }
    @Benchmark public Target kotlinReflection() { return kotlinReflect.call(input); }
    @Benchmark public Target reflectLite() { return lite.call(input); }
    @Benchmark public Target indexedLite() { return liteAdapter.call(input); }
    @Benchmark public Target adapter() { return generated.call(input); }
    @Benchmark public Target typed() { return factory.invoke(input); }
}
