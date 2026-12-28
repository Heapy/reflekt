import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.OutputStream;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;

/** Isolate the JDK's descriptor cache from Kotlin, Reflekt and a plugin's own references. */
public final class SerializationQueue {
    public static final class Owner {}

    private static WeakReference<ClassLoader> save(boolean write, boolean collectWhileLive) throws Exception {
        URL classes = SerializationQueue.class.getProtectionDomain().getCodeSource().getLocation();
        try (URLClassLoader child = new URLClassLoader(new URL[] { classes }, ClassLoader.getPlatformClassLoader())) {
            Class<?> type = child.loadClass(Owner.class.getName());
            if (type.getClassLoader() != child) throw new AssertionError("Wrong declaring loader");
            if (write) {
                try (ObjectOutputStream out = new ObjectOutputStream(OutputStream.nullOutputStream())) {
                    out.writeObject(type);
                }
            }
            if (collectWhileLive) {
                for (int i = 0; i < 3; i++) collect();
            }
            Reference.reachabilityFence(type);
            return new WeakReference<>(child);
        }
    }

    private static void collect() throws InterruptedException {
        System.gc();
        Thread.sleep(25L);
    }

    private static boolean unloaded(WeakReference<ClassLoader> loader) throws InterruptedException {
        for (int i = 0; i < 40 && loader.get() != null; i++) collect();
        return loader.get() == null;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(System.getProperty("java.runtime.version"));
        if (!unloaded(save(false, true))) throw new AssertionError("Without serialization");
        if (!unloaded(save(true, false))) throw new AssertionError("Released before GC");
        WeakReference<ClassLoader> loader = save(true, true);
        System.out.println("Unloaded before another lookup = " + unloaded(loader));
        ObjectStreamClass.lookup(String.class);
        if (!unloaded(loader)) throw new AssertionError("Still retained after descriptor lookup");
        System.out.println("Unloaded after another lookup = true");
    }
}
