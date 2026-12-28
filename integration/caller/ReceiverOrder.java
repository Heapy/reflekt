import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.StringJoiner;
import perf.Receivers;

/** Exercise both cursors outside the profiled JVM, including the wrap to index zero. */
public final class ReceiverOrder {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(Receivers.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        if (!Files.isSameFile(jar, Path.of(entries[0]))) throw new AssertionError(jar);
        // Reflekt and Reflekt with Full can package identical application bytecode.
        var digest = MessageDigest.getInstance("SHA-256");
        var row = new StringJoiner(" ");
        for (String entry : entries) row.add(HexFormat.of().formatHex(digest.digest(Files.readAllBytes(Path.of(entry)))));
        System.out.println(row);
        for (String size : args) {
            var shared = new Receivers.Shared();
            shared.count = Integer.parseInt(size);
            shared.setup();
            var pair = new Receivers();
            var direct = new Receivers();
            var invoke = new Receivers();
            var find = new Receivers();
            var results = new StringBuilder(size);
            for (int i = 0; i < 2 * shared.count; i++) {
                results.append(' ').append(pair.invokePair(shared))
                       .append(' ').append(direct.direct(shared))
                       .append(' ').append(invoke.invoke(shared))
                       .append(' ').append(find.findAndInvoke(shared));
            }
            System.out.println(results);
        }
    }
}
