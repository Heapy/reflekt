package perf;

import java.util.concurrent.TimeUnit;
import kotlin.reflect.KCallable;
import org.openjdk.jmh.annotations.*;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class Borrowed {
    @Param("arity0") public String count;
    private KCallable<?> method;
    private Object[] arguments;
    private int expected;

    @Setup
    public void setup() {
        prepare(1);
    }

    private void prepare(int sign) {
        expected = 17 * sign;
        var receiver = new BorrowedTarget(expected);
        String name = count.replace("nullBound", "nullable").replace("exactLong", "widen");
        method = BorrowedLookupKt.borrowed(BorrowedTarget.class, name);
        if (!name.equals(method.getName())) throw new AssertionError(method.getName());
        if (count.startsWith("arity")) {
            int n = Integer.parseInt(count.substring(5));
            arguments = new Object[n + 1];
            arguments[0] = receiver;
            for (int i = 1; i <= n; i++) {
                int value = sign * (i % 2 == 0 ? -i : i);
                arguments[i] = value;
                expected += i * value;
            }
        } else {
            Object value;
            switch (count.replace("More", "")) {
                case "bounded" -> {
                    value = new StringBuilder(sign == 1 ? "reflekt" : "test");
                    expected += sign == 1 ? 7 : 4;
                }
                case "nullable" -> {
                    value = sign * 11;
                    expected += sign * 11;
                }
                case "nullBound" -> {
                    value = null;
                    expected += 3;
                }
                case "widen" -> {
                    value = (short) (sign * 61);
                    expected += sign * 61;
                }
                case "exactLong" -> {
                    value = sign * 61L;
                    expected += sign * 61;
                }
                case "vararg" -> {
                    value = new CharSequence[]{"abc", new StringBuilder(sign == 1 ? "xy" : "wxyz")};
                    expected += sign == 1 ? 7 : 11;
                }
                default -> throw new IllegalArgumentException(count);
            }
            if (count.endsWith("More")) {
                arguments = new Object[]{receiver, 5 * sign, 7 * sign, value};
                expected += 19 * sign;
            } else {
                arguments = new Object[]{receiver, value};
            }
        }
        Object[] original = arguments.clone();
        for (int i = 0; i < 2; i++) {
            int actual = invoke();
            if (actual != expected) throw new AssertionError(count + " expected " + expected + ", got " + actual);
            for (int j = 0; j < original.length; j++) {
                if (original[j] != arguments[j]) throw new AssertionError(count + " modified slot " + j);
            }
        }
    }

    @Benchmark
    public int invoke() {
        return (int) method.call(arguments);
    }

    private void report() {
        StringBuilder proof = new StringBuilder(count).append(" ").append(method.getClass().getName());
        for (Object arg : arguments) proof.append(" ").append(arg == null ? "null" : arg.getClass().getTypeName());
        System.out.println(proof);
    }

    public static void main(String[] args) {
        var test = new Borrowed();
        if (args[0].equals("--check")) {
            for (int i = 1; i < args.length; i++) {
                test.count = args[i];
                test.setup();
                test.report();
                test.prepare(-1);
                test.report();
            }
            return;
        }
        test.count = args[0];
        test.setup();
        System.out.print(test.count + " " + test.method.getClass().getName() + " ");
        AllocationProbe.run(args, () -> AllocationProbe.result = test.invoke());
        if (AllocationProbe.result != test.expected) throw new AssertionError(test.count);
    }
}
