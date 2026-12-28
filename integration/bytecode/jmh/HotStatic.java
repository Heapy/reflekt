package perf;

import golden.StaticKt;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class HotStatic {
    @Param("unverified") public String artifact;
    private int index;

    @Setup public void setup() throws Exception {
        Fixture.verify(artifact, StaticKt.class);
        if (!literalFlag() || !liteFlag() || !"number".equals(literalProperty())) throw new AssertionError();
    }

    @Benchmark public boolean literalFlag() { return StaticKt.literalFlag(); }
    @Benchmark public boolean liteFlag() { return StaticKt.liteFlag(); }
    @Benchmark public String literalProperty() { return StaticKt.literalProperty(index); }

    public static void main(String[] args) throws Exception {
        var state = new HotStatic();
        state.artifact = args[0];
        state.setup();
    }
}
