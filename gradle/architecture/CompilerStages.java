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

    private static final Type RESOLVED = Type.getObjectType(PLUGIN + "resolution/ResolvedCall");
    private static final Type REPLACEMENT = Type.getObjectType(PLUGIN + "generation/Replacement");

    /** Indexed and fused routes report their input decision. A specialization reports the emitted replacement. */
    static void checkDecisions(ClassNode lowering) throws AnalyzerException {
        var required = Set.of("visitCall", "fuse", "emit");
        var missing = new HashSet<>(required);
        for (var method : lowering.methods) {
            if ((method.access & ACC_BRIDGE) != 0 || !required.contains(method.name)) continue;
            checkRoute(lowering.name, method);
            missing.remove(method.name);
        }
        check(missing.isEmpty(), "Missing resolution consumers " + missing);
    }

    private static void checkRoute(String owner, MethodNode method) throws AnalyzerException {
        boolean emit = method.name.equals("emit");
        var origins = new Origins();
        var frames = new Analyzer<>(origins).analyze(owner, method);
        var decisions = new HashSet<AbstractInsnNode>();
        var generated = new HashSet<AbstractInsnNode>();
        var emitted = new HashSet<AbstractInsnNode>();
        var reports = new HashSet<AbstractInsnNode>();
        var outputs = new HashSet<AbstractInsnNode>();
        if (emit) check(Arrays.stream(Type.getArgumentTypes(method.desc)).filter(REPLACEMENT::equals).count() == 1,
            "Ambiguous replacement parameter");
        for (var insn : method.instructions) {
            var frame = frames[method.instructions.indexOf(insn)];
            if (frame == null) continue;
            if (emit && insn.getOpcode() == ARETURN) {
                checkGetter(frame.getStack(frame.getStackSize() - 1), "getExpression", origins, method, frames);
                outputs.add(insn);
            }
            if (!(insn instanceof MethodInsnNode call)) continue;
            if (call.owner.equals(owner) && call.name.equals("emit")) {
                var source = frame.getStack(frame.getStackSize() - 1).insns;
                check(source.size() == 1, "Ambiguous replacement in " + method.name);
                emitted.addAll(source);
                continue;
            }
            boolean report = call.owner.equals(PLUGIN + "diagnostics/CoverageReport");
            if (!report && !call.owner.startsWith(PLUGIN + "generation/")) continue;
            boolean indexed = call.owner.equals(PLUGIN + "generation/IndexedCallGenerator");
            if (indexed && method.name.equals("fuse") && call.name.equals("singleMember")) outputs.add(call);
            var args = Type.getArgumentTypes(call.desc);
            for (int i = 0; i < args.length; i++) {
                if (!args[i].equals(RESOLVED)) continue;
                var source = frame.getStack(frame.getStackSize() - args.length + i);
                check(source.insns.size() == 1, "Ambiguous decision in " + method.name);
                if (emit) checkGetter(source, "getDecision", origins, method, frames);
                else decisions.addAll(source.insns);
                if (report && call.name.equals("record")) reports.add(call);
                if (indexed && method.name.equals("visitCall") && call.name.equals("lower")) outputs.add(call);
                if (Type.getReturnType(call.desc).equals(REPLACEMENT)) generated.add(call);
            }
        }
        requireCoverage(owner, method, reports, outputs);
        if (!emit) {
            check(decisions.size() == 1 && decisions.iterator().next() instanceof MethodInsnNode producer &&
                producer.owner.equals(owner) && producer.name.equals("resolve"),
                "Diverging resolution decisions in " + method.name);
            check(!generated.isEmpty() && generated.equals(emitted), "Unreported replacement in " + method.name);
        }
    }

    private static void requireCoverage(String owner, MethodNode method, Set<AbstractInsnNode> reports,
                                        Set<AbstractInsnNode> outputs) {
        check(!reports.isEmpty(), "Missing coverage in " + method.name);
        check(!outputs.isEmpty(), "Missing resolution consumers in " + method.name);
        var edges = before(owner, method, reports);
        var pending = new ArrayDeque<Integer>();
        var seen = new HashSet<Integer>();
        pending.add(0);
        while (!pending.isEmpty()) {
            int index = pending.remove();
            if (!seen.add(index)) continue;
            check(!outputs.contains(method.instructions.get(index)), method.name + " emits before coverage");
            pending.addAll(edges.getOrDefault(index, Set.of()));
        }
    }

    private static void checkGetter(SourceValue source, String getter, Origins origins, MethodNode method,
                                    Frame<SourceValue>[] frames) {
        String divergence = "Diverging resolution in " + method.name + " through " + getter;
        check(source.insns.size() == 1 && source.insns.iterator().next() instanceof MethodInsnNode call &&
            call.owner.equals(REPLACEMENT.getInternalName()) && call.name.equals(getter), divergence);
        var frame = frames[method.instructions.indexOf(source.insns.iterator().next())];
        check(frame.getStack(frame.getStackSize() - 1).insns.equals(Set.of(origins.replacement)), divergence);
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
        final AbstractInsnNode replacement = new LabelNode();

        Origins() { super(ASM9); }
        // The default empty origin loses argument identity at a branch merge.
        @Override public SourceValue newParameterValue(boolean instance, int local, Type type) {
            if (type.equals(REPLACEMENT)) return new SourceValue(1, replacement);
            return new SourceValue(type.getSize(), new VarInsnNode(type.getOpcode(ILOAD), local));
        }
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
