package perf;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Map;
import javax.management.MBeanServer;
import javax.management.ObjectName;
import kotlin.Lazy;

/** Process-local observer. A latency process never initializes JMX or requests a collection. */
public final class HeapProbe {
    private static String histogram() throws Exception {
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        return (String) server.invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"),
            "gcClassHistogram", new Object[] {new String[0]}, new String[] {String[].class.getName()});
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    // Read the two actual file cache layouts only after the final sample. Never trigger a lazy file.
    private static int opened(String index, int total) throws ReflectiveOperationException {
        if (index.equals("none")) return 0;
        Object lookup = Class.forName(index).getMethod("getLookup").invoke(null);
        if (((Lazy<?>) field(lookup, "complete")).isInitialized()) return total;
        int opened = 0;
        for (Object group : ((Map<?, ?>) field(lookup, "files")).values()) {
            if (group instanceof Map<?, ?> map) {
                opened += map.size();
            } else {
                for (Object slot : (Object[]) group) {
                    if (slot != null && ((Lazy<?>) slot).isInitialized()) opened++;
                }
            }
        }
        return opened;
    }

    private static void collect(String label) throws Exception {
        System.out.println(label);
        System.out.print(histogram());
    }

    public static void main(String[] args) throws Exception {
        int count = Integer.parseInt(args[0]);
        int width = Integer.parseInt(args[1]);
        boolean memory = args[2].equals("memory");
        Class<?>[] classes = new Class<?>[count];
        long[] first = new long[count];
        long[] repeat = new long[count];
        long load = System.nanoTime();
        for (int i = 0; i < count; i++) {
            classes[i] = Class.forName(i == 0 ? "perf.Sample" : "perf.Extra" + i);
        }
        load = System.nanoTime() - load;
        if (memory) {
            histogram(); // Initialize the observer before counting live objects.
            collect("BEFORE");
        }
        for (int i = 0; i < count; i++) first[i] = SurveyKt.inspect(classes[i], width);
        for (int i = 0; i < count; i++) repeat[i] = SurveyKt.inspect(classes[i], width);
        if (memory) collect("AFTER");
        System.out.println("OPENED " + opened(args[3], Integer.parseInt(args[4])));
        System.out.println("LOAD " + load);
        System.out.println("FIRST " + Arrays.toString(first));
        System.out.println("REPEAT " + Arrays.toString(repeat));
    }
}
