package architecture;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import org.objectweb.asm.tree.ClassNode;
import static architecture.Bytecode.*;
import static org.objectweb.asm.Opcodes.*;

/** Provider entry points, generated call targets and inline constants are part of the index contract. */
final class IndexAbi {
    private static final Set<String> CONTRACT = Set.of("index/ReflektIndex", "index/ReflektDirectory",
        "index/ReflektIndexMetadata", "index/IndexSink", "metadata/MetadataBuilder", "model/FlagsKt",
        "model/ClassOperation", "invocation/IndexedInvoker", "invocation/PairInvoker", "invocation/TripleInvoker",
        "platform/PlatformFallback",
        "Reflekt", "Reflekt$UseDefault", "Classes", "Objects", "Functions", "ClassQuery", "ObjectQuery", "FunctionQuery", "CallableQuery");

    static int version(Map<String, Bytecode> classes) {
        return (int) classes.get(ROOT + "contract/IndexFormat").type.fields.stream()
            .filter(f -> f.name.equals("VERSION")).findFirst().orElseThrow().value;
    }

    static Set<String> constants(Map<String, Bytecode> classes, String... owners) {
        var constants = new TreeSet<String>();
        for (String owner : owners) {
            for (var field : classes.get(ROOT + owner).type.fields) {
                if (field.value != null) constants.add(owner + "." + field.name + "=" + field.value);
            }
        }
        return constants;
    }

    // Kotlin file facades and multifile classes can have arbitrary @JvmName values.
    private static boolean facade(ClassNode type) {
        if (type.visibleAnnotations == null) return false;
        for (var annotation : type.visibleAnnotations) {
            if (!annotation.desc.equals("Lkotlin/Metadata;")) continue;
            int kind = annotation.values.indexOf("k");
            return kind >= 0 && Set.of(2, 4, 5).contains(annotation.values.get(kind + 1));
        }
        return false;
    }

    static SortedSet<String> surface(Map<String, Bytecode> classes) {
        var result = new TreeSet<String>();
        result.addAll(constants(classes, "contract/IndexFormat"));
        for (String owner : CONTRACT) check(classes.containsKey(ROOT + owner), "Missing index owner " + owner);
        for (var source : classes.values()) {
            var c = source.type;
            if (!c.name.startsWith(ROOT)) continue;
            String name = c.name.substring(ROOT.length());
            // The compiler can address a top-level helper in any package by its CallableId.
            if (!CONTRACT.contains(name) && !facade(c)) continue;
            result.add("class " + name + " " + c.access + " " + c.superName + " " + c.interfaces + " " + c.signature);
            for (var f : c.fields) {
                if ((f.access & (ACC_PUBLIC | ACC_PROTECTED)) != 0)
                    result.add(name + "." + f.name + " " + f.access + " " + f.desc + " " + f.signature + " " + f.value);
            }
            for (var m : c.methods) {
                if ((m.access & (ACC_PUBLIC | ACC_PROTECTED)) != 0)
                    result.add(name + "." + m.name + m.desc + " " + m.access + " " + m.signature + " " + m.annotationDefault);
            }
        }
        return result;
    }

    private static byte[] encode(SortedSet<String> entries) {
        return (String.join("\n", entries) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    static String fingerprint(SortedSet<String> entries) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(encode(entries)));
    }

    static void decision(List<String> ledger, int version, String signature) {
        int previous = 0;
        String last = "";
        for (String row : ledger) {
            if (row.isBlank() || row.startsWith("#")) continue;
            String[] parts = row.split("\t", 4);
            check(parts.length == 4 && !parts[3].isBlank(), "Missing index compatibility rationale: " + row);
            int next = Integer.parseInt(parts[0]);
            boolean valid = switch (parts[1]) {
                case "baseline" -> previous == 0 && next > 0;
                case "compatible" -> previous > 0 && next == previous && !last.equals(parts[2]);
                case "breaking" -> previous > 0 && next > previous;
                default -> false;
            };
            check(valid && parts[2].length() == 64, "Invalid index compatibility decision: " + row);
            HexFormat.of().parseHex(parts[2]);
            previous = next;
            last = parts[2];
        }
        check(version == previous && signature.equals(last),
            "Generated ABI changed. Review build/reports/architecture/generated-index-abi.txt, " +
            "then append an explicit compatible or breaking decision in gradle/generated-index-abi.tsv " +
            "(format " + version + ", SHA-256 " + signature + ").");
    }

    static void verify(Map<String, Bytecode> runtime, Path ledger, Path reports) throws Exception {
        int format = version(runtime);
        var annotations = runtime.get(ROOT + "index/ReflektIndex").type.invisibleAnnotations;
        check(annotations != null, "Missing provider metadata");
        var metadata = annotations.stream().filter(a -> a.desc.equals("L" + ROOT + "index/ReflektIndexMetadata;"))
            .findFirst().orElseThrow();
        int slot = metadata.values.indexOf("format");
        check(slot >= 0 && metadata.values.get(slot + 1).equals(format), "Provider annotation differs from IndexFormat");
        var entries = surface(runtime);
        Files.write(reports.resolve("generated-index-abi.txt"), encode(entries));
        decision(Files.readAllLines(ledger), format, fingerprint(entries));
    }
}
