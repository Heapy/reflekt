package architecture;

import java.util.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static architecture.Bytecode.*;
import static org.objectweb.asm.Opcodes.*;

/** Validate the compiled DevKit target. Ignore debug tables and textual package names. */
final class CompilerStages {
    private static final Set<String> MUTATORS = Set.of("set", "add", "addAll", "clear", "remove", "removeAt",
        "addFirst", "addLast", "removeFirst", "removeLast", "removeFirstOrNull", "removeLastOrNull",
        "removeAll", "retainAll", "replaceAll", "removeIf", "sort", "sortWith", "reverse",
        "swap", "fill", "rotate", "shuffle", "copy");
    private static final Set<String> JAVA_VIEWS = Set.of("iterator", "listIterator", "subList", "reversed",
        "synchronizedList", "checkedList");
    private static final Set<String> KOTLIN_VIEWS = Set.of("asReversed", "asReversedMutable");

    static void verify(Map<String, Bytecode> classes) throws AnalyzerException {
        for (var file : classes.values()) verify(file);
        Boundaries.requireCall(classes, "plugin/diagnostics/CoverageReport", "record",
            PLUGIN + "resolution/ResolvedCall", "getResolution");
        Boundaries.requireCall(classes, "plugin/ReflectionLowering", "resolve",
            PLUGIN + "resolution/ReflectionResolver", "resolve");
        checkDecisions(classes.get(PLUGIN + "ReflectionLowering").type);
    }

    /** The same pre-optimization resolution must reach coverage and code generation. */
    static void checkDecisions(ClassNode lowering) throws AnalyzerException {
        var routes = new HashSet<String>();
        for (var method : lowering.methods) {
            if (!method.name.equals("visitCall") && !method.name.equals("fuse")) continue;
            var frames = new Analyzer<>(new Origins()).analyze(lowering.name, method);
            var sources = new HashSet<AbstractInsnNode>();
            for (var insn : method.instructions) {
                if (!(insn instanceof MethodInsnNode call) ||
                    !(call.owner.equals(PLUGIN + "diagnostics/CoverageReport") ||
                      call.owner.startsWith(PLUGIN + "generation/"))) continue;
                var args = Type.getArgumentTypes(call.desc);
                for (int i = 0; i < args.length; i++) {
                    if (!args[i].equals(Type.getObjectType(PLUGIN + "resolution/ResolvedCall"))) continue;
                    var frame = frames[method.instructions.indexOf(call)];
                    var source = frame.getStack(frame.getStackSize() - args.length + i).insns;
                    check(source.size() == 1, "Ambiguous decision in " + method.name);
                    sources.addAll(source);
                    if (method.name.equals("visitCall")) routes.add(call.owner + "." + call.name);
                }
            }
            if (!sources.isEmpty()) {
                check(sources.size() == 1 && sources.iterator().next() instanceof MethodInsnNode producer &&
                    producer.owner.equals(lowering.name) && producer.name.equals("resolve"),
                    "Diverging resolution decisions in " + method.name);
            }
        }
        check(routes.contains(PLUGIN + "diagnostics/CoverageReport.record") &&
            routes.contains(PLUGIN + "generation/IndexedCallGenerator.lower"), "Missing resolution consumers");
    }

    static void verify(Bytecode file) throws AnalyzerException {
        String owner = file.type.name;
        if (!owner.startsWith(PLUGIN)) return;
        String path = owner.substring(PLUGIN.length());
        if (!path.contains("/")) return;
        String stage = path.substring(0, path.indexOf('/'));
        if (!Set.of("recognition", "analysis", "resolution", "diagnostics", "optimization").contains(stage)) return;
        for (String ref : file.references) {
            boolean emit = ref.startsWith(PLUGIN + "generation/") || ref.startsWith(IR + "builders/") ||
                ref.startsWith(IR + "expressions/impl/") || ref.startsWith(IR + "declarations/impl/") ||
                ref.equals(IR + "declarations/IrFactory");
            check(!emit, owner + " can emit IR through " + ref);
            if (stage.equals("optimization")) {
                check(!ref.startsWith(PLUGIN + "resolution/") && !ref.startsWith(PLUGIN + "diagnostics/"),
                    owner + " decides operation eligibility through " + ref);
            }
            if (stage.equals("diagnostics")) {
                check(!ref.startsWith(PLUGIN + "recognition/ReflectionRecognizer") &&
                    !ref.startsWith(PLUGIN + "resolution/ReflectionResolver"), owner + " repeats analysis through " + ref);
            }
        }
        for (var call : file.calls) {
            String name = call.name();
            if (stage.equals("diagnostics") && call.owner().startsWith(PLUGIN + "resolution/")) {
                check(!name.equals("<init>") && !name.startsWith("copy"), owner + " creates its own decision " + call);
            }
            if (call.owner().startsWith(IR)) {
                check(!name.startsWith("set") && !name.startsWith("put") && !name.startsWith("transform") &&
                    !name.startsWith("replace") && !name.startsWith("patch") && !name.startsWith("add"),
                    owner + " mutates IR through " + call);
            }
        }
        for (var method : file.type.methods) checkWrites(owner, method);
    }

    private static void checkWrites(String owner, MethodNode method) throws AnalyzerException {
        Frame<SourceValue>[] frames = null;
        for (var insn : method.instructions) {
            if (insn instanceof FieldInsnNode field && field.owner.startsWith(IR)) {
                check(insn.getOpcode() != PUTFIELD && insn.getOpcode() != PUTSTATIC,
                    owner + " writes IR field " + field.owner + "." + field.name);
            }
            int depth;
            if (insn.getOpcode() == AASTORE) depth = 3;
            else if (insn instanceof MethodInsnNode call && MUTATORS.contains(call.name) &&
                    (call.owner.startsWith("java/util/") || call.owner.startsWith("kotlin/collections/"))) {
                depth = Type.getArgumentCount(call.desc) + (call.getOpcode() == INVOKESTATIC ? 0 : 1);
            } else continue;
            if (frames == null) frames = new Analyzer<>(new Origins()).analyze(owner, method);
            var frame = frames[method.instructions.indexOf(insn)];
            if (frame == null || depth == 0) continue;
            for (var source : frame.getStack(frame.getStackSize() - depth).insns) {
                if (source instanceof MethodInsnNode read && read.owner.startsWith(IR)) {
                    throw new IllegalStateException(owner + "." + method.name +
                        " mutates an IR collection from " + read.owner + "." + read.name);
                }
            }
        }
    }

    /** Track the original IR getter through local variables, casts and collection views, but not copies. */
    private static final class Origins extends SourceInterpreter {
        Origins() { super(ASM9); }
        @Override public SourceValue copyOperation(AbstractInsnNode insn, SourceValue value) { return value; }
        @Override public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue value) {
            return insn.getOpcode() == CHECKCAST ? value : super.unaryOperation(insn, value);
        }
        @Override public SourceValue naryOperation(AbstractInsnNode insn, List<? extends SourceValue> values) {
            if (insn instanceof MethodInsnNode call && !values.isEmpty()) {
                // Java List.reversed is a view. Kotlin reversed makes a copy.
                if (call.owner.startsWith("java/util/") && JAVA_VIEWS.contains(call.name)) return values.get(0);
                if (call.owner.startsWith("kotlin/collections/") && KOTLIN_VIEWS.contains(call.name)) return values.get(0);
            }
            return super.naryOperation(insn, values);
        }
    }
}
