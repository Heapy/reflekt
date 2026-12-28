package perf;

public final class CallerWork {
    public static void main(String[] args) throws Exception {
        var shared = new Receivers.Shared();
        String[] parts = args[3].split("-");
        shared.count = Integer.parseInt(parts[1]);
        if (!parts[0].equals("invokePair") || !parts[2].equals(args[5])) throw new AssertionError(args[3]);
        shared.setup();
        CallerAllocation.run(args, Receivers.class, result -> {
            var state = new Receivers();
            return () -> result.value = state.invokePair(shared);
        });
    }
}
