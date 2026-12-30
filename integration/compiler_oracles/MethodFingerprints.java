import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Compare methods independently of class constant pool order, source lines and local debug names. */
public final class MethodFingerprints {
    private static final String PREFIX = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/";

    public static void main(String[] args) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var jar = new ZipFile(args[0])) {
            for (var entry : Collections.list(jar.entries())) {
                String path = entry.getName();
                if (!path.startsWith(PREFIX) || !path.endsWith(".class")) continue;
                String version = path.substring(PREFIX.length()).split("/", 2)[0];
                var reader = new ClassReader(jar.getInputStream(entry).readAllBytes());
                var owner = new ClassNode();
                reader.accept(owner, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                for (MethodNode method : owner.methods) {
                    // A fresh pool per method keeps an edit in a sibling out of this fingerprint.
                    var out = new ClassWriter(0);
                    out.visit(owner.version, owner.access, owner.name, null, owner.superName, null);
                    method.accept(out);
                    out.visitEnd();
                    System.out.println(String.join("\t", version, owner.name, method.name, method.desc,
                            HexFormat.of().formatHex(digest.digest(out.toByteArray()))));
                }
            }
        }
    }
}
