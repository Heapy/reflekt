/** Run in fresh JVMs with different counts of unrelated identity hashes. */
public final class ConversionOrder {
    public ConversionOrder(int amount, boolean enabled) { throw new AssertionError("constructor entered"); }
    public static void accept(int amount, boolean enabled) { throw new AssertionError("method entered"); }

    private interface Attempt {
        void run() throws ReflectiveOperationException;
    }

    private static String cause(Attempt attempt) throws ReflectiveOperationException {
        try {
            attempt.run();
            throw new AssertionError("invalid arguments accepted");
        } catch (IllegalArgumentException ex) {
            return ex.getCause() == null ? "none" : ex.getCause().getClass().getSimpleName();
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        var ctor = ConversionOrder.class.getConstructor(int.class, boolean.class);
        var method = ConversionOrder.class.getMethod("accept", int.class, boolean.class);
        int count = Integer.parseInt(args[0]);
        for (int i = 0; i < count; i++) System.identityHashCode(new Object());
        var created = cause(() -> ctor.newInstance(null, 3));
        var invoked = cause(() -> method.invoke(null, null, 3));
        System.out.println(created + " " + invoked);
    }
}
