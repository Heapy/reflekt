package architecture;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

import static org.objectweb.asm.Opcodes.*;

/** Linkage dependencies include synthetic methods, handles, signatures, annotations and indy bootstrap arguments. */
final class Bytecode {
    static final String ROOT = "io/heapy/reflekt/";
    static final String PLUGIN = ROOT + "plugin/";
    static final String IR = "org/jetbrains/kotlin/ir/";
    record Member(String owner, String name, String descriptor) {}
    final ClassNode type = new ClassNode();
    final Set<String> references = new TreeSet<>();
    final Set<Member> calls = new LinkedHashSet<>();
    final Set<Member> fields = new LinkedHashSet<>();

    Bytecode(byte[] bytes) {
        new ClassReader(bytes).accept(new ClassRemapper(type, new Remapper(ASM9) {
            @Override public String map(String name) {
                references.add(name);
                return name;
            }
            @Override public String mapFieldName(String owner, String name, String descriptor) {
                fields.add(new Member(owner, name, descriptor));
                return name;
            }
            @Override public String mapMethodName(String owner, String name, String descriptor) {
                calls.add(new Member(owner, name, descriptor));
                return name;
            }
        }), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    static Map<String, Bytecode> read(Path path) throws IOException {
        var classes = new TreeMap<String, Bytecode>();
        if (Files.isDirectory(path)) {
            try (var files = Files.walk(path)) {
                for (var file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                    add(classes, Files.readAllBytes(file));
                }
            }
        } else {
            try (var zip = new ZipFile(path.toFile())) {
                for (var entry : Collections.list(zip.entries())) {
                    if (!entry.getName().endsWith(".class")) continue;
                    try (var input = zip.getInputStream(entry)) {
                        add(classes, input.readAllBytes());
                    }
                }
            }
        }
        check(!classes.isEmpty(), "Missing class files in " + path);
        return classes;
    }

    static void add(Map<String, Bytecode> classes, byte[] bytes) {
        var source = new Bytecode(bytes);
        String name = source.type.name;
        check(classes.putIfAbsent(name, source) == null, "Duplicate class " + name);
    }

    /** Normal control flow ends at a successful gate. Catch handlers remain reachable if it throws. */
    static Map<Integer, Set<Integer>> before(String owner, MethodNode method, Set<AbstractInsnNode> gates) {
        var edges = new HashMap<Integer, Set<Integer>>();
        var flow = new Analyzer<>(new BasicInterpreter()) {
            private void add(int from, int to) {
                edges.computeIfAbsent(from, ignored -> new HashSet<>()).add(to);
            }
            @Override protected void newControlFlowEdge(int from, int to) {
                if (!gates.contains(method.instructions.get(from))) add(from, to);
            }
            @Override protected boolean newControlFlowExceptionEdge(int from, int to) {
                add(from, to);
                return true;
            }
        };
        try {
            flow.analyze(owner, method);
        } catch (AnalyzerException failure) {
            throw new IllegalStateException("Cannot inspect " + owner + "." + method.name, failure);
        }
        return edges;
    }

    static void check(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }
}
