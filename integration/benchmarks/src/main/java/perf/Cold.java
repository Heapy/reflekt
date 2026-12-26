package perf;

/** One uncached lookup and construction per process. */
public class Cold {
    public static void main(String[] args) throws Exception {
        long start = System.nanoTime();
        Target value = switch (args[0]) {
            case "direct" -> new Target(42);
            case "java" -> Target.class.getConstructor(int.class).newInstance(42);
            case "kotlin" -> kotlin.jvm.JvmClassMappingKt.getKotlinClass(Target.class).getConstructors().iterator().next().call(42);
            case "lite" -> kotlinx.reflect.lite.jvm.JvmClassMappingKt.getLiteKClass(Target.class).getConstructors().iterator().next().call(42);
            case "indexedLite" -> TargetKt.liteAdapter().call(42);
            case "adapter" -> TargetKt.adapter().call(42);
            case "typed" -> TargetKt.factory().invoke(42);
            default -> throw new IllegalArgumentException(args[0]);
        };
        long elapsed = System.nanoTime() - start;
        if (value.getNumber() != 42) throw new AssertionError();
        System.out.println(elapsed);
    }
}
