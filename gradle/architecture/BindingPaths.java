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
        var pending = new ArrayDeque<Integer>();
        var seen = new BitSet();
        pending.add(0);
        while (!pending.isEmpty()) {
            int index = pending.remove();
            if (seen.get(index)) continue;
            seen.set(index);
            var insn = method.instructions.get(index);
            int op = insn.getOpcode();
            check(!(op >= IRETURN && op <= RETURN) && !directTarget(insn),
                owner + "." + method.name + " reaches a target or return before binding at instruction " + index);
            pending.addAll(edges.getOrDefault(index, Set.of()));
        }
    }

    private static boolean directTarget(AbstractInsnNode insn) {
        String function = ROOT + "invocation/GeneratedFunction";
        if (insn instanceof FieldInsnNode field) return field.owner.equals(function) && field.name.equals("body");
        return insn instanceof MethodInsnNode call && call.owner.equals(function)
            && (call.name.equals("invoke") || call.name.startsWith("invoke$"));
    }
}
