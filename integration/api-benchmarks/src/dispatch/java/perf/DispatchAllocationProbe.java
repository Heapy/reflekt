package perf;

/** DispatchCalls is compiled only in the rotating-receiver workload. */
public final class DispatchAllocationProbe {
    public static void main(String[] args) {
        DispatchCalls calls = new DispatchCalls();
        calls.setup();
        Runnable task = switch (args[0]) {
            case "direct" -> () -> AllocationProbe.result = calls.direct();
            case "invoke" -> () -> AllocationProbe.result = calls.invoke();
            case "findAndInvoke" -> () -> AllocationProbe.result = calls.findAndInvoke();
            case "invokeDefault" -> () -> AllocationProbe.result = calls.invokeDefault();
            case "read" -> () -> AllocationProbe.result = calls.read();
            default -> throw new IllegalArgumentException(args[0]);
        };
        AllocationProbe.run(args, task);
        int delta = switch (args[0]) {
            case "read" -> 0;
            case "invokeDefault" -> 7;
            default -> 1234;
        };
        if (AllocationProbe.result != 1031 + delta) throw new AssertionError("Wrong result for " + args[0]);
    }
}
