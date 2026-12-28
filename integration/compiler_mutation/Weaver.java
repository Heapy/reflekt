import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Inventory the actual DevKit payloads. Mutations preserve the stack type and control-flow graph. */
public final class Weaver implements Opcodes {
    private static final String PREFIX = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/";

    private static String operator(int op, MethodNode method, AbstractInsnNode previous) {
        return switch (op) {
            case IRETURN -> method.desc.endsWith(")Z") ? "boolean-return" :
                    method.desc.endsWith(")I") ? "int-return" : null;
            case IFEQ, IFNE -> previous instanceof MethodInsnNode call && call.desc.endsWith(")Z")
                    ? "boolean-test" : "zero-test";
            case IFNULL, IFNONNULL -> "null-test";
            case IFLT, IFGT, IFLE, IFGE, IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGT, IF_ICMPLE, IF_ICMPGE -> "range-test";
            case IF_ACMPEQ, IF_ACMPNE -> "identity-test";
            case IADD, ISUB, IMUL, IDIV, IREM -> "arithmetic";
            case IAND, IOR, IXOR, ISHL, ISHR, IUSHR -> "bitwise";
            default -> null;
        };
    }

    private static String kind(MethodNode m) {
        if ((m.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) return "synthetic";
        if (m.name.startsWith("<")) return "initializer";
        if (Set.of("hashCode", "equals", "toString").contains(m.name)) return "identity";
        if (m.name.startsWith("component") || m.name.equals("copy")) return "data";
        return "body";
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static void inventory(ZipFile jar, Path out) throws IOException {
        try (var classes = Files.newBufferedWriter(out.resolve("classes.tsv"));
             var sites = Files.newBufferedWriter(out.resolve("sites.tsv"));
             var methods = Files.newBufferedWriter(out.resolve("methods.tsv"))) {
            for (ZipEntry file : Collections.list(jar.entries())) {
                String name = file.getName();
                if (!name.startsWith(PREFIX) || !name.endsWith(".class")) continue;
                String version = name.substring(PREFIX.length()).split("/", 2)[0];
                ClassNode owner = read(jar.getInputStream(file).readAllBytes());
                if (!name.equals(PREFIX + version + "/" + owner.name + ".class") ||
                        name.contains("..") || name.contains("//") || name.contains("\\")) {
                    throw new IOException("Malformed DevKit class entry " + name);
                }
                classes.write(String.join("\t", version, owner.name, owner.sourceFile,
                        Objects.toString(owner.outerClass, ""), Integer.toString(owner.methods.size())) + "\n");
                if (owner.sourceDebug != null) {
                    var path = out.resolve("smap").resolve(version).resolve(owner.name + ".txt");
                    Files.createDirectories(path.getParent());
                    Files.writeString(path, owner.sourceDebug);
                }
                for (MethodNode m : owner.methods) {
                    String key = String.join("\t", version, owner.name, m.name, m.desc, kind(m), owner.sourceFile);
                    int line = 0, index = 0, points = 0;
                    AbstractInsnNode previous = null;
                    for (AbstractInsnNode node : m.instructions) {
                        if (node instanceof LineNumberNode ln) line = ln.line;
                        int op = node.getOpcode();
                        String family = operator(op, m, previous);
                        if (family != null) {
                            sites.write(key + "\t" + family + "\t" + line + "\t" + op + "\t" + index + "\n");
                            points++;
                        }
                        if (op >= 0) previous = node;
                        index++;
                    }
                    methods.write(key + "\t" + points + "\n");
                }
            }
        }
    }

    private static int replace(int op) {
        return switch (op) {
            case IFEQ -> IFNE;
            case IFNE -> IFEQ;
            case IFNULL -> IFNONNULL;
            case IFNONNULL -> IFNULL;
            case IFLT -> IFGE;
            case IFGE -> IFLT;
            case IFGT -> IFLE;
            case IFLE -> IFGT;
            case IF_ICMPEQ -> IF_ICMPNE;
            case IF_ICMPNE -> IF_ICMPEQ;
            case IF_ICMPLT -> IF_ICMPGE;
            case IF_ICMPGE -> IF_ICMPLT;
            case IF_ICMPGT -> IF_ICMPLE;
            case IF_ICMPLE -> IF_ICMPGT;
            case IF_ACMPEQ -> IF_ACMPNE;
            case IF_ACMPNE -> IF_ACMPEQ;
            case IADD -> ISUB;
            case ISUB, IMUL -> IADD;
            case IDIV, IREM -> IMUL;
            case IAND -> IOR;
            case IOR, IXOR -> IAND;
            case ISHL -> ISHR;
            case ISHR, IUSHR -> ISHL;
            default -> throw new IllegalArgumentException("Unrecognized opcode " + op);
        };
    }

    private record Point(String name, String descriptor, int index, int op, int id, boolean local) {}

    private static void apply(ClassNode owner, Point point, boolean mutate, boolean marker) {
        MethodNode method = owner.methods.stream().filter(m ->
            m.name.equals(point.name) && m.desc.equals(point.descriptor)).findFirst().orElseThrow();
        AbstractInsnNode original = method.instructions.get(point.index);
        if (original.getOpcode() != point.op) throw new IllegalStateException("Plan does not match bytecode");
        InsnList extra = new InsnList();
        if (marker) {
            extra.add(new LdcInsnNode(point.id));
            extra.add(new MethodInsnNode(INVOKESTATIC, "io/heapy/reflekt/campaign/Hit", "record", "(I)V", false));
        }
        if (mutate && point.op == IRETURN) {
            extra.add(new InsnNode(ICONST_1));
            extra.add(new InsnNode(method.desc.endsWith(")Z") ? IXOR : IADD));
        }
        method.instructions.insertBefore(original, extra);
        if (!mutate || point.op == IRETURN) return;
        if (original instanceof JumpInsnNode jump) jump.setOpcode(replace(point.op));
        else method.instructions.set(original, new InsnNode(replace(point.op)));
    }

    private static void write(ClassNode owner, Path out) throws IOException {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        owner.accept(writer);
        Files.createDirectories(out.getParent());
        Files.write(out, writer.toByteArray());
    }

    private static void weave(ZipFile jar, Path out, Path selection) throws IOException {
        Map<String, List<Point>> classes = new TreeMap<>();
        for (String line : Files.readAllLines(selection)) {
            String[] fields = line.split("\t");
            Point point = new Point(fields[2], fields[3], Integer.parseInt(fields[4]),
                                    Integer.parseInt(fields[5]), Integer.parseInt(fields[6]), fields[7].equals("1"));
            classes.computeIfAbsent(fields[0] + "/" + fields[1], k -> new ArrayList<>()).add(point);
        }
        for (var entry : classes.entrySet()) {
            String key = entry.getKey();
            String version = key.split("/", 2)[0];
            byte[] original = jar.getInputStream(jar.getEntry(PREFIX + key + ".class")).readAllBytes();
            ClassNode coverage = read(original);
            // Descending positions keep every original instruction index valid within its method.
            entry.getValue().sort(Comparator.comparingInt(Point::index).reversed());
            for (Point point : entry.getValue()) {
                apply(coverage, point, false, true);
                if (!point.local) continue;
                for (String arm : List.of("marked", "plain")) {
                    ClassNode mutant = read(original);
                    apply(mutant, point, true, arm.equals("marked"));
                    write(mutant, out.resolve(arm + "/" + version + "/" + point.id + ".class"));
                }
            }
            write(coverage, out.resolve("coverage/" + key + ".class"));
        }
    }

    public static void main(String[] args) throws IOException {
        try (ZipFile jar = new ZipFile(args[0])) {
            Path out = Files.createDirectories(Path.of(args[1]));
            if (args.length == 2) inventory(jar, out);
            else weave(jar, out, Path.of(args[2]));
        }
    }
}
