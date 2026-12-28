package perf;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.util.Arrays;
import javax.management.MBeanServer;
import javax.management.ObjectName;

/** Process-local observer. A latency process never initializes JMX or requests a collection. */
public final class HeapProbe {
    private static String histogram() throws Exception {
        MBeanServer server = ManagementFactory.getPlatformMBeanServer();
        return (String) server.invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"),
            "gcClassHistogram", new Object[] {new String[0]}, new String[] {String[].class.getName()});
    }

    private static String pools() {
        long metaspace = -1;
        long classSpace = -1;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            switch (pool.getName()) {
                case "Metaspace" -> metaspace = pool.getUsage().getUsed();
                case "Compressed Class Space" -> classSpace = pool.getUsage().getUsed();
            }
        }
        if (metaspace < 0 || classSpace < 0) {
            throw new IllegalStateException("Expected HotSpot Metaspace and Compressed Class Space pools");
        }
        return "POOLS metaspace=" + metaspace + " classSpace=" + classSpace;
    }

    private static void collect(String label) throws Exception {
        System.out.println(label);
        String live = histogram();
        System.out.println(pools());
        System.out.print(live);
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
            pools();
            collect("BEFORE");
        }
        for (int i = 0; i < count; i++) first[i] = SurveyKt.inspect(classes[i], width);
        for (int i = 0; i < count; i++) repeat[i] = SurveyKt.inspect(classes[i], width);
        if (memory) collect("AFTER");
        System.out.println("OPENED " + ProviderFiles.opened(args[3], Integer.parseInt(args[4])));
        System.out.println("LOAD " + load);
        System.out.println("FIRST " + Arrays.toString(first));
        System.out.println("REPEAT " + Arrays.toString(repeat));
    }
}
