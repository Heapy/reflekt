package perf;

import java.util.concurrent.TimeUnit;
import kotlin.reflect.KCallable;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class BodyCalls {
    @Param("javaCtor4") public String count;
    private static volatile Object result;
    private BodyRoute route;
    private KCallable<?> method;
    private Object[] arguments;
    private int input;
    private boolean fresh;
    private int expected;
    private String checked;

    @Setup
    public void setup() throws ReflectiveOperationException {
        prepare(1234);
    }

    private void prepare(int x) throws ReflectiveOperationException {
        input = x;
        fresh = count.startsWith("kotlin");
        int shape = switch (count.substring(fresh ? 6 : 4)) {
            case "Ctor4" -> 0;
            case "Ctor10" -> 1;
            case "Default3" -> 2;
            case "Checked3" -> 3;
            default -> throw new IllegalArgumentException(count);
        };
        route = new BodyRoute(shape);
        method = BodyLookupKt.resolved(route.getMethod());
        arguments = new Object[shape == 1 ? 10 : 4];
        for (int i = 0; i < arguments.length; i++) arguments[i] = x + i;
        if (shape > 1) arguments[0] = route.getTarget();
        expected = shape == 0 ? 10 * x + 20 : shape == 1 ? 55 * x + 330 : 9 * x + 37;
        checked = checkedBody(method);
        if (!checked.equals("-") && Boolean.parseBoolean(checked) != (shape == 3)) {
            throw new AssertionError(count + " checkedBody=" + checked);
        }
        Object[] original = arguments.clone();
        verify(invoke());
        for (int i = 0; i < original.length; i++) {
            if (arguments[i] != original[i]) throw new AssertionError(count + " changed slot " + i);
        }
    }

    // Only the post-split runtime has the checked-body flag. Inspect its actual target during setup.
    private static String checkedBody(Object target) throws ReflectiveOperationException {
        if (target.getClass().getName().equals("io.heapy.reflekt.lite.FunctionAdapter")) {
            var field = target.getClass().getSuperclass().getDeclaredField("target");
            field.setAccessible(true);
            target = field.get(target);
        }
        if (!target.getClass().getName().equals("io.heapy.reflekt.invocation.GeneratedFunction")) return "-";
        return target.getClass().getMethod("getCheckedBody").invoke(target).toString();
    }

    @Benchmark
    public Object invoke() {
        return fresh ? route.fresh(input) : method.call(arguments);
    }

    private void verify(Object value) {
        int n = count.endsWith("Ctor4") ? ((Four) value).getTotal()
              : count.endsWith("Ctor10") ? ((Ten) value).getTotal() : (Integer) value;
        if (n != expected) throw new AssertionError(count + " produced " + n);
    }

    // Outside timed forks, distinguish eager validation from validation in the exception handler.
    private String invalidSlot() {
        if (checked.equals("-")) return "-";
        Object[] bad = arguments.clone();
        bad[bad.length - 1] = "not an Int";
        try {
            method.call(bad);
        } catch (IllegalArgumentException failure) {
            var trace = failure.getStackTrace();
            for (int i = 1; i < trace.length; i++) {
                if (trace[i].getClassName().equals("io.heapy.reflekt.invocation.GeneratedFunction")
                        && trace[i].getMethodName().startsWith("invoke$")) {
                    return trace[i - 1].getClassName() + "." + trace[i - 1].getMethodName();
                }
            }
            throw failure;
        }
        throw new AssertionError("Invalid argument accepted");
    }

    private void report() {
        System.out.println(count + " " + method.getClass().getName() + " " + method.getName()
            + " " + method.getParameters().size() + " " + method.getParameters().get(3).isOptional()
            + " " + checked + " " + input + " " + expected + " " + fresh + " " + invalidSlot());
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        var test = new BodyCalls();
        if (args[0].equals("--check")) {
            for (int i = 1; i < args.length; i++) {
                test.count = args[i];
                test.setup();
                test.report();
                test.prepare(-31);
                test.report();
            }
            return;
        }
        test.count = args[0];
        test.setup();
        System.out.print(test.count + " " + test.method.getClass().getName() + " ");
        AllocationProbe.run(args, () -> result = test.invoke());
        test.verify(result);
    }
}
