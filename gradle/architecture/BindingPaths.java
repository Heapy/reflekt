package architecture;

import java.util.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import static architecture.Bytecode.*;
import static org.objectweb.asm.Opcodes.*;

/** Reachability before the first successful binder call, including paths through catch blocks. */
final class BindingPaths {
    static void verify(String owner, MethodNode method, Set<AbstractInsnNode> gates) {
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
        if (owner.equals(ROOT + "runtime/CallableAdaptersKt") && method.name.equals("unitResult"))
            verifyResumes(owner, method, gates, edges);
        checkPaths(owner, method, edges, 0);
    }

    // Only the two saved states follow a successful call to the binder. Verify the state
    // writes and follow each resume leg separately through the Kotlin failure check and Unit return.
    private static void verifyResumes(String owner, MethodNode method, Set<AbstractInsnNode> gates,
                                      Map<Integer, Set<Integer>> edges) {
        String frame = owner + "$unitResult$1";
        var states = new HashSet<Integer>();
        for (var gate : gates) {
            var write = gate.getPrevious();
            check(isLabel(write, PUTFIELD, frame), "Missing Unit continuation state");
            int state = write.getPrevious().getOpcode() - ICONST_0;
            check(states.add(state), "Repeated Unit continuation state");
        }
        check(states.equals(Set.of(1, 2)), "Unexpected Unit continuation states");
        TableSwitchInsnNode resume = null;
        for (var insn : method.instructions) {
            if (!(insn instanceof TableSwitchInsnNode table)) continue;
            check(resume == null && table.min == 0 && table.max == 2 && isLabel(insn.getPrevious(), GETFIELD, frame),
                "Unexpected Unit continuation switch");
            resume = table;
        }
        check(resume != null && new HashSet<>(resume.labels).size() == 3 && !resume.labels.contains(resume.dflt),
            "Missing or aliased Unit continuation labels");
        for (int state : states) {
            int label = method.instructions.indexOf(resume.labels.get(state));
            checkPaths(owner, method, edges, label);
            edges.get(method.instructions.indexOf(resume)).remove(label);
        }
    }

    private static boolean isLabel(AbstractInsnNode insn, int opcode, String frame) {
        return insn instanceof FieldInsnNode field && field.getOpcode() == opcode
            && field.owner.equals(frame) && field.name.equals("label") && field.desc.equals("I");
    }

    private static void checkPaths(String owner, MethodNode method, Map<Integer, Set<Integer>> edges, int start) {
        record Step(int index, boolean checked) {}
        var pending = new ArrayDeque<Step>();
        var seen = new HashSet<Step>();
        pending.add(new Step(start, false));
        while (!pending.isEmpty()) {
            var step = pending.remove();
            if (!seen.add(step)) continue;
            int index = step.index();
            var insn = method.instructions.get(index);
            int op = insn.getOpcode();
            boolean returning = op >= IRETURN && op <= RETURN;
            boolean unit = step.checked() && op == ARETURN && insn.getPrevious() instanceof FieldInsnNode field
                && field.getOpcode() == GETSTATIC && field.owner.equals("kotlin/Unit") && field.name.equals("INSTANCE");
            check((!returning || unit) && !directTarget(insn),
                owner + "." + method.name + " reaches a target or return before binding at instruction " + index);
            boolean resumed = start != 0 && insn instanceof MethodInsnNode call && call.getOpcode() == INVOKESTATIC
                && call.owner.equals("kotlin/ResultKt") && call.name.equals("throwOnFailure")
                && call.desc.equals("(Ljava/lang/Object;)V");
            // Only fallthrough proves successful resumption. A catch handler must not convert failure to success.
            for (int next : edges.getOrDefault(index, Set.of()))
                pending.add(new Step(next, step.checked() || resumed && next == index + 1));
        }
    }

    private static boolean directTarget(AbstractInsnNode insn) {
        String function = ROOT + "invocation/GeneratedFunction";
        if (insn instanceof FieldInsnNode field) return field.owner.equals(function) && field.name.equals("body");
        return insn instanceof MethodInsnNode call && call.owner.equals(function)
            && (call.name.equals("invoke") || call.name.startsWith("invoke$"));
    }
}
