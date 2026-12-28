package perf;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Check the packaged consumer, JMH driver and every dependency inside each fork before warmup. */
final class Fixture {
    static void verify(String expected, Class<?> target) throws Exception {
        var classpath = MessageDigest.getInstance("SHA-256");
        var file = MessageDigest.getInstance("SHA-256");
        String[] jars = System.getProperty("java.class.path").split(Pattern.quote(File.pathSeparator), -1);
        var loaded = Path.of(target.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!Files.isSameFile(loaded, Path.of(jars[0]))) throw new IllegalStateException("Shadowed consumer JAR");
        for (String path : jars) {
            classpath.update(file.digest(Files.readAllBytes(Path.of(path))));
        }
        if (!HexFormat.of().formatHex(classpath.digest()).equals(expected)) {
            throw new IllegalStateException("JMH classpath differs from the verified fixture");
        }
    }
}
