package perf;

import java.lang.reflect.Field;
import java.util.Map;
import kotlin.Lazy;

final class ProviderFiles {
    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    // Read the two actual file cache layouts only after the final sample. Never trigger a lazy file.
    static int opened(String index, int total) throws ReflectiveOperationException {
        if (index.equals("none")) return 0;
        Object lookup = Class.forName(index).getMethod("getLookup").invoke(null);
        return count(lookup, total);
    }

    static int count(Object lookup, int total) throws ReflectiveOperationException {
        // Both layouts clear the file cache after publication. Reading the getter would force it.
        try {
            if (field(lookup, "catalog") != null) return total;
        } catch (NoSuchFieldException legacy) {
            if (((Lazy<?>) field(lookup, "complete")).isInitialized()) return total;
        }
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
}
