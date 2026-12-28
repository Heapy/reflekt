package perf;

public final class CallerWork {
    public static void main(String[] args) throws Exception {
        if (!args[5].equals("1")) throw new AssertionError(args[5]);
        CallerAllocation.run(args, PrivateHandles.class, result -> {
            var state = new PrivateHandles();
            state.setup();
            return switch (args[3]) {
                case "findFunction" -> () -> result.object = state.findFunction();
                case "findProperty" -> () -> result.object = state.findProperty();
                case "invoke" -> () -> result.value = state.invoke();
                case "read" -> () -> result.value = state.read();
                default -> throw new AssertionError(args[3]);
            };
        });
    }
}
