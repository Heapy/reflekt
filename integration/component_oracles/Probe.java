import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.zip.ZipFile;
import org.jetbrains.org.objectweb.asm.ClassReader;
import org.jetbrains.org.objectweb.asm.Opcodes;
import org.jetbrains.org.objectweb.asm.tree.ClassNode;

/** Single-line, lossless protocol. Unexpected stderr and malformed stdout invalidate a trial. */
public final class Probe {
    static void emit(String key, Object value) {
        String encoded = Base64.getEncoder().encodeToString(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
        System.out.println(key + "\t" + encoded);
    }

    static void stamp() {
        String owner = System.getProperty("phase.owner");
        ClassLoader loader = Probe.class.getClassLoader();
        try {
            Class<?> type = Class.forName(owner.replace('/', '.'), false, loader);
            try (var bytes = type.getResourceAsStream("/" + owner + ".class")) {
                emit("loaded", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes.readAllBytes())));
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot verify phase owner", e);
        }
    }

    /** Independently verify the emitted JVM signatures without loading the consumer classes. */
    public static void main(String[] args) throws Exception {
        try (ZipFile jar = new ZipFile(args[0])) {
            for (var entry : java.util.Collections.list(jar.entries())) {
                if (!entry.getName().endsWith(".class")) continue;
                ClassNode owner = new ClassNode();
                new ClassReader(jar.getInputStream(entry).readAllBytes()).accept(owner, ClassReader.SKIP_CODE);
                for (var method : owner.methods) {
                    if ((method.access & Opcodes.ACC_PUBLIC) != 0)
                        System.out.println(owner.name + "." + method.name + method.desc);
                }
            }
        }
    }
}
