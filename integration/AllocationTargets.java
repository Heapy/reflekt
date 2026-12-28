package perf;

import java.util.Arrays;

/** Installed only in allocation probe projects. The timed benchmark sources stay identical. */
public final class AllocationTargets {
    private static final class Completed {}

    public static void main(String[] args) throws ReflectiveOperationException {
        Class.forName(args[0]).getMethod("main", String[].class)
            .invoke(null, (Object) Arrays.copyOfRange(args, 1, 5));
        // A class-load marker separates the original probe from this independent setup.
        Class.forName("perf.AllocationTargets$Completed");
        boolean dispatch = args[0].equals("perf.DispatchAllocationProbe");
        Object calls = Class.forName(dispatch ? "perf.DispatchCalls" : "perf.ApiCalls")
            .getConstructor().newInstance();
        calls.getClass().getMethod("setup").invoke(calls);
        System.out.println(ProcessHandle.current().pid() + " " + args[5]);
        Object[] workloads = dispatch ? (Object[]) field(calls, "routes") : new Object[] {field(calls, "calls")};
        for (Object work : workloads) {
            boolean read = args[1].equals("read");
            Object handle = field(work, read ? (dispatch ? "number" : "property") : "method");
            Object target = handle.getClass().getName().endsWith("Adapter") ? field(handle, "original") : handle;
            Object body;
            if (read) {
                body = target.getClass().getName().startsWith("perf.ReflektIndex_") ? target : field(target, "read");
            } else if (target.getClass().getName().startsWith("perf.ReflektIndex_")) {
                // In the original runtime the unbound reference looks up its GeneratedFunction.
                Object declaration = Class.forName("io.heapy.reflekt.DetailsKt")
                    .getMethod("indexedCallable", kotlin.reflect.KCallable.class).invoke(null, target);
                body = field(declaration, "invoke");
            } else {
                body = field(field(target, "canonical"), "body");
            }
            System.out.println(field(work, "value").getClass().getName() + " " +
                handle.getClass().getName() + " " + body.getClass().getName());
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException inherited) {
                // Inspect the superclass of a Lite adapter.
            }
        }
        throw new NoSuchFieldException(owner.getClass().getName() + "." + name);
    }
}
