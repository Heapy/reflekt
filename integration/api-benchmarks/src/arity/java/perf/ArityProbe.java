package perf;

/** Use ArgumentCount's actual @Setup and @Benchmark for both checks and caller-thread accounting. */
public final class ArityProbe {
    private static ArgumentCount setup(String count) {
        var test = new ArgumentCount();
        test.count = Integer.parseInt(count);
        test.setup();
        return test;
    }

    private static void report(ArgumentCount test) {
        int value = test.invoke();
        if (value != 456 + test.count * test.input) throw new AssertionError(test.count);
        System.out.println(test.count + " " + test.calls.owner() + " " + test.input + " " + value);
    }

    public static void main(String[] args) {
        if (args[0].equals("--check")) {
            for (int i = 1; i < args.length; i++) {
                var test = setup(args[i]);
                report(test);
                test.input = -31;
                report(test);
            }
            return;
        }
        var test = setup(args[0]);
        System.out.print(test.count + " " + test.calls.owner() + " ");
        AllocationProbe.run(args, () -> AllocationProbe.result = test.invoke());
        if (AllocationProbe.result != 456 + test.count * test.input) throw new AssertionError(test.count);
    }
}
