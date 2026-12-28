package perf;

import golden.DynamicKt;
import golden.Target;
import java.util.concurrent.TimeUnit;
import kotlin.jvm.JvmClassMappingKt;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class HotDynamic {
    @Param("unverified") public String artifact;
    private kotlin.reflect.KClass<Target> type;
    private kotlinx.reflect.lite.KClass<Target> lite;
    private Target target;
    private int input;

    @Setup public void setup() throws Exception {
        Fixture.verify(artifact, DynamicKt.class);
        type = JvmClassMappingKt.getKotlinClass(Target.class);
        lite = DynamicKt.liteType(Target.class);
        target = new Target(456);
        input = 1234;
        if (findAndConstruct().getNumber() != input || findAndInvoke() != 1690 || liteInvoke() != 1690) {
            throw new AssertionError();
        }
    }

    @Benchmark public Target findAndConstruct() { return DynamicKt.findAndConstruct(type, input); }
    @Benchmark public int findAndInvoke() { return DynamicKt.findAndInvoke(type, target, input); }
    @Benchmark public int liteInvoke() { return DynamicKt.liteInvoke(lite, target, input); }

    public static void main(String[] args) throws Exception {
        var state = new HotDynamic();
        state.artifact = args[0];
        state.setup();
    }
}
