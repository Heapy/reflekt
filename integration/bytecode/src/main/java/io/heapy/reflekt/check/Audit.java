package io.heapy.reflekt.check;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.util.CheckClassAdapter;
import org.objectweb.asm.util.Printer;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.jar.JarFile;

import static org.objectweb.asm.Opcodes.*;

/** Match the verification loader to the packaged application's exact runtime classpath. */
public final class Audit {
    private static void row(String kind, Object... fields) {
        var line = new StringBuilder(kind);
        for (Object field : fields) {
            String text = field == null ? "-" : field.toString();
            if (text.indexOf('\t') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
                throw new IllegalStateException("Non-tabular classfile name");
            }
            line.append('\t').append(text);
        }
        System.out.println(line);
    }

    private static void constant(String site, Object value) {
        if (value instanceof Handle handle) {
            row("HANDLE", site, handle.getTag(), handle.getOwner(), handle.getName(), handle.getDesc());
        } else if (value instanceof ConstantDynamic dynamic) {
            constant(site, dynamic.getBootstrapMethod());
            for (int i = 0; i < dynamic.getBootstrapMethodArgumentCount(); i++) {
                constant(site, dynamic.getBootstrapMethodArgument(i));
            }
        }
    }

    private static void instructions(String owner, MethodNode method) {
        String site = owner + "." + method.name + method.desc;
        for (var instruction : method.instructions) {
            int opcode = instruction.getOpcode();
            if (instruction instanceof MethodInsnNode call) {
                row("CALL", site, Printer.OPCODES[opcode], call.owner, call.name, call.desc);
            } else if (instruction instanceof FieldInsnNode field) {
                row("ACCESS", site, Printer.OPCODES[opcode], field.owner, field.name, field.desc);
            } else if (opcode >= ACONST_NULL && opcode <= ICONST_5) {
                row("PUSH", site, Printer.OPCODES[opcode]);
            } else if (instruction instanceof JumpInsnNode jump) {
                AbstractInsnNode target = jump.label;
                while (target.getOpcode() < 0) target = target.getNext();
                row("CONTROL", site, Printer.OPCODES[opcode] + " -> " + Printer.OPCODES[target.getOpcode()]);
            } else if (opcode == LOOKUPSWITCH || opcode == TABLESWITCH ||
                       opcode == ATHROW || opcode >= IRETURN && opcode <= RETURN) {
                row("CONTROL", site, Printer.OPCODES[opcode]);
            } else if (instruction instanceof InvokeDynamicInsnNode dynamic) {
                row("INDY", site, dynamic.name, dynamic.desc);
                constant(site, dynamic.bsm);
                for (Object argument : dynamic.bsmArgs) constant(site, argument);
            } else if (instruction instanceof LdcInsnNode load) {
                constant(site, load.cst);
            } else if (instruction instanceof TypeInsnNode type && (opcode == NEW || opcode == ANEWARRAY)) {
                row("ALLOC", site, Printer.OPCODES[opcode], type.desc);
            } else if (instruction instanceof TypeInsnNode type) {
                row("TYPE", site, Printer.OPCODES[opcode], type.desc);
            } else if (instruction instanceof IntInsnNode array && opcode == NEWARRAY) {
                row("ALLOC", site, "NEWARRAY", array.operand);
            } else if (instruction instanceof MultiANewArrayInsnNode array) {
                row("ALLOC", site, "MULTIANEWARRAY", array.desc);
            }
        }
    }

    static void consumer(ClassReader reader, ClassLoader loader) {
        var node = new ClassNode();
        reader.accept(new CheckClassAdapter(node, false), 0);
        // verify() prints analyzer failures instead of throwing them.
        var diagnostics = new StringWriter();
        CheckClassAdapter.verify(reader, loader, false, new PrintWriter(diagnostics));
        if (!diagnostics.toString().isBlank()) {
            throw new IllegalStateException(reader.getClassName() + "\n" + diagnostics);
        }
        // Resolving declared methods forces JVM verification without executing <clinit>.
        // ASM's analyzer infers its own frames even when the stored StackMapTable is wrong.
        try {
            Class.forName(node.name.replace('/', '.'), false, loader).getDeclaredMethods();
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("Absent consumer class " + node.name, missing);
        }
        if ((node.access & ACC_SYNTHETIC) != 0) row("SOURCE", node.name, node.sourceFile);
        if (node.signature != null) row("SIGNATURE", node.name, node.signature);
        for (var field : node.fields) {
            row("FIELD", node.name, field.name, field.desc, field.access, field.signature);
        }
        for (var method : node.methods) {
            if (method.signature != null) row("SIGNATURE", node.name + "." + method.name + method.desc, method.signature);
            instructions(node.name, method);
        }
    }

    private static void scan(Path jar, String mode, ClassLoader loader) throws IOException {
        int count = 0;
        try (var file = new JarFile(jar.toFile())) {
            for (var entries = file.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                byte[] bytes;
                try (var stream = file.getInputStream(entry)) {
                    bytes = stream.readAllBytes();
                }
                ClassReader reader = new ClassReader(bytes);
                var shape = new Classfile(reader);
                String owner = reader.getClassName();
                count++;
                if (mode.equals("runtime")) {
                    shape.rejectCompilerApi(bytes);
                    continue;
                }
                row("CLASS", owner, reader.getAccess(), shape.poolSlots());
                for (var method : shape.methods()) {
                    row("METHOD", owner, method.name(), method.descriptor(), method.access(), method.bytes());
                }
                if (mode.equals("consumer")) consumer(reader, loader);
            }
        }
        if (count == 0) throw new IllegalArgumentException("Empty JAR " + jar);
        row("JAR", jar.getFileName(), count);
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) throw new IllegalArgumentException("Expected consumer, limits or runtime and JAR paths");
        for (int i = 1; i < args.length; i++) {
            var jar = Path.of(args[i]).toAbsolutePath();
            switch (args[0]) {
                case "consumer" -> {
                    var urls = new ArrayList<URL>();
                    urls.add(jar.toUri().toURL());
                    try (var directory = Files.newDirectoryStream(jar.getParent(), "*.jar")) {
                        for (var path : directory) if (!path.equals(jar)) urls.add(path.toUri().toURL());
                    }
                    try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
                        scan(jar, args[0], loader);
                    }
                }
                case "runtime", "limits" -> scan(jar, args[0], null);
                default -> throw new IllegalArgumentException(args[0]);
            }
        }
    }
}
