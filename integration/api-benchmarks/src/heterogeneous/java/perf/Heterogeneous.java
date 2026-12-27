package perf;

import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReferenceArray;
import kotlin.jvm.JvmClassMappingKt;
import kotlin.reflect.KClass;
import org.openjdk.jmh.annotations.*;

/** Rotate through the same dynamic member lookup as DispatchCalls, with a different class per route. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
public class Heterogeneous {
    private static final int SLOTS = 128;

    @Param({"1", "2", "32", "128", "256", "512", "1024"})
    public int count;

    private int cursor;
    private int input = 1234;
    private Route[] routes;
    private String evidence;
    private FileOutputStream output;
    private byte[] sample;

    private static int slot(Class<?> type) {
        return type.hashCode() & (SLOTS - 1);
    }

    // Identity hashes are assigned independently by each VM. Pick the collision in that VM.
    private static int[] select(Endpoint[] values, int count) {
        if (values.length != 1024) throw new AssertionError("Wrong endpoint pool");
        if (count < 1 || count > values.length || Integer.bitCount(count) != 1) throw new AssertionError(count);
        int[] first = new int[SLOTS];
        Arrays.fill(first, -1);
        int[] selected = new int[count];
        for (int i = 0; i < values.length; i++) {
            Class<?> type = values[i].getClass();
            if (!type.getName().equals("perf.Handler" + i)) throw new AssertionError("Wrong class at " + i);
            if (count != 2) {
                if (i < count) selected[i] = i;
            } else if (selected[1] == 0) {
                int slot = slot(type);
                if (first[slot] == -1) first[slot] = i;
                else {
                    selected[0] = first[slot];
                    selected[1] = i;
                }
            }
        }
        if (count == 2 && selected[0] == selected[1]) throw new AssertionError("No collision");
        return selected;
    }

    // No checking, cache inspection or class selection in the timed operation.
    @Setup
    public void setup() throws ReflectiveOperationException, IOException {
        Endpoint[] values = HandlersKt.endpoints();
        int[] selected = select(values, count);
        routes = new Route[count];
        HashSet<Class<?>> types = new HashSet<>();
        Class<?>[] first = new Class<?>[SLOTS];
        int occupied = 0;
        for (int i = 0; i < count; i++) {
            Endpoint value = values[selected[i]];
            if (!types.add(value.getClass())) throw new AssertionError("Repeated class at " + i);
            int slot = slot(value.getClass());
            if (first[slot] == null) {
                first[slot] = value.getClass();
                occupied++;
            }
            routes[i] = new Route(value);
        }
        if (count == 2 && occupied != 1) throw new AssertionError("Pair does not collide");
        cursor = 0;
        for (int id : selected) {
            if (findAndInvoke() != 1000 + id + input) throw new AssertionError("Wrong result for Handler" + id);
        }
        cursor = 0;
        evidence = "classes=" + types.size() + " slots=" + occupied + " index=" + verifyOwners(first);
        // Prepare the report before warmup so the last GC sample does not include encoding or file creation.
        String path = System.getenv("REFLEKT_SLOT_SAMPLE");
        if (path != null) {
            sample = (evidence + "\n").getBytes(StandardCharsets.US_ASCII);
            output = new FileOutputStream(Files.createFile(Path.of(path)).toFile());
        }
    }

    private static String verifyOwners(Class<?>[] first) throws ReflectiveOperationException {
        Class<?> index;
        try {
            index = Class.forName("io.heapy.reflekt.index.IndexKt", false, Heterogeneous.class.getClassLoader());
        } catch (ClassNotFoundException legacyOrControl) {
            return "absent";
        }
        Field table;
        try {
            table = index.getDeclaredField("local");
        } catch (NoSuchFieldException classValueOnly) {
            return "classvalue";
        }
        table.setAccessible(true);
        AtomicReferenceArray<?> slots = (AtomicReferenceArray<?>) table.get(null);
        if (slots.length() != SLOTS) throw new AssertionError("Unexpected local table size");
        for (int i = 0; i < SLOTS; i++) {
            if (first[i] == null) continue;
            Object entry = slots.get(i);
            if (entry == null) throw new AssertionError("No indexed owner at " + i);
            KClass<?> type = (KClass<?>) entry.getClass().getMethod("getType").invoke(entry);
            if (JvmClassMappingKt.getJavaClass(type) != first[i]) throw new AssertionError("Unexpected owner at " + i);
        }
        return "local";
    }

    @Benchmark
    public int findAndInvoke() {
        return routes[cursor++ & (routes.length - 1)].findAndInvoke(input);
    }

    @TearDown(Level.Trial)
    public void record() throws IOException {
        if (output != null) {
            try { output.write(sample); } finally { output.close(); }
        }
    }

    public static void main(String[] args) throws ReflectiveOperationException, IOException {
        Heterogeneous fixture = new Heterogeneous();
        fixture.count = Integer.parseInt(args[0]);
        fixture.setup();
        fixture.record();
        System.out.println(fixture.evidence);
    }
}
