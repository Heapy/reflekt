import java.util.*;
import java.util.zip.ZipFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Offline triage of the original DevKit payloads. No code is loaded from the plugin. */
public final class BranchPaths implements Opcodes {
    private static final String PREFIX = "META-INF/kotlin/plugin/io.heapy.reflekt/versions/";

    // A conservative, intraprocedural check. Refuse cycles, handlers, switches and subroutine calls.
    // Even an uncaught throw here might be handled by the caller.
    private static Set<AbstractInsnNode> throwing(MethodNode method) {
        Set<AbstractInsnNode> unsafe = new HashSet<>();
        for (TryCatchBlockNode region : method.tryCatchBlocks)
            for (AbstractInsnNode n = region.start; n != region.end; n = n.getNext()) unsafe.add(n);
        Set<AbstractInsnNode> result = new HashSet<>();
        int count;
        do {
            count = result.size();
            for (AbstractInsnNode n = method.instructions.getLast(); n != null; n = n.getPrevious()) {
                if (unsafe.contains(n)) continue;
                int opcode = n.getOpcode();
                if (opcode == ATHROW) {
                    result.add(n);
                } else if (opcode == JSR || opcode == RET || opcode == TABLESWITCH || opcode == LOOKUPSWITCH ||
                           (opcode >= IRETURN && opcode <= RETURN)) {
                    continue;
                } else if ((opcode == GOTO || result.contains(n.getNext())) &&
                           (!(n instanceof JumpInsnNode jump) || result.contains(jump.label))) {
                    result.add(n);
                }
            }
        } while (result.size() != count);
        return result;
    }

    private static AbstractInsnNode destination(AbstractInsnNode n) {
        Set<AbstractInsnNode> visited = new HashSet<>();
        while (n != null && visited.add(n)) {
            if (n.getOpcode() == GOTO) n = ((JumpInsnNode)n).label;
            else if (n.getOpcode() < 0) n = n.getNext();
            else return n;
        }
        return null;
    }

    // Kotlin's inline any/all/none skip iteration on empty collections. Match only the
    // instanceof guard. Reversing the following isEmpty test can skip nonempty inputs.
    private static boolean emptyShortcut(JumpInsnNode jump, AbstractInsnNode previous) {
        if (jump.getOpcode() != IFEQ || !(previous instanceof TypeInsnNode type) ||
            type.getOpcode() != INSTANCEOF || !type.desc.equals("java/util/Collection")) return false;
        AbstractInsnNode load = previous.getPrevious();
        while (load != null && load.getOpcode() < 0) load = load.getPrevious();
        if (!(load instanceof VarInsnNode source) || source.getOpcode() != ALOAD) return false;

        AbstractInsnNode test = destination(jump.getNext());
        AbstractInsnNode loop = destination(jump.label);
        if (!loads(test, source.var) || !loads(loop, source.var)) return false;
        AbstractInsnNode cast = destination(test.getNext());
        if (!(cast instanceof TypeInsnNode check) || check.getOpcode() != CHECKCAST || !check.desc.equals(type.desc))
            return false;
        AbstractInsnNode empty = destination(cast.getNext());
        if (!call(empty, type.desc, "isEmpty", "()Z") ||
            !(destination(empty.getNext()) instanceof JumpInsnNode iterate) ||
            iterate.getOpcode() != IFEQ || destination(iterate.label) != loop) return false;

        AbstractInsnNode iterator = destination(loop.getNext());
        if (!call(iterator, "java/lang/Iterable", "iterator", "()Ljava/util/Iterator;") ||
            !(destination(iterator.getNext()) instanceof VarInsnNode store) || store.getOpcode() != ASTORE) return false;
        AbstractInsnNode read = destination(store.getNext());
        if (!loads(read, store.var)) return false;
        AbstractInsnNode more = destination(read.getNext());
        if (!call(more, "java/util/Iterator", "hasNext", "()Z") ||
            !(destination(more.getNext()) instanceof JumpInsnNode done) || done.getOpcode() != IFEQ) return false;
        AbstractInsnNode shortcut = destination(iterate.getNext());
        AbstractInsnNode exhausted = destination(done.label);
        if (shortcut == null || exhausted == null ||
            (shortcut.getOpcode() != ICONST_0 && shortcut.getOpcode() != ICONST_1) ||
            shortcut.getOpcode() != exhausted.getOpcode()) return false;
        AbstractInsnNode join = destination(shortcut.getNext());
        return join != null && join == destination(exhausted.getNext());
    }

    private static boolean loads(AbstractInsnNode n, int slot) {
        return n instanceof VarInsnNode load && load.getOpcode() == ALOAD && load.var == slot;
    }

    private static boolean call(AbstractInsnNode n, String owner, String name, String descriptor) {
        return n instanceof MethodInsnNode call && call.getOpcode() == INVOKEINTERFACE &&
                call.owner.equals(owner) && call.name.equals(name) && call.desc.equals(descriptor);
    }

    static String kind(JumpInsnNode jump, Set<AbstractInsnNode> throwsHere) {
        AbstractInsnNode fall = jump.getNext();
        if (throwsHere.contains(fall) || throwsHere.contains(jump.label)) {
            if (throwsHere.contains(fall) && throwsHere.contains(jump.label)) return "both_throw";
            return throwsHere.contains(fall) ? "fallthrough_throws" : "target_throws";
        }
        AbstractInsnNode taken = destination(jump.label);
        if (taken != null && taken == destination(fall)) return "same_destination";
        AbstractInsnNode previous = jump.getPrevious();
        while (previous != null && previous.getOpcode() < 0) previous = previous.getPrevious();
        if (emptyShortcut(jump, previous)) return "empty_shortcut";
        if (previous instanceof MethodInsnNode call && call.name.equals("hasNext") && call.desc.equals("()Z") &&
            (call.owner.equals("java/util/Iterator") || call.owner.equals("java/util/ListIterator"))) return "iterator";
        return null;
    }

    public static void main(String[] args) throws Exception {
        try (ZipFile jar = new ZipFile(args[0])) {
            for (var entry : Collections.list(jar.entries())) {
                String path = entry.getName();
                if (!path.startsWith(PREFIX) || !path.endsWith(".class")) continue;
                String version = path.substring(PREFIX.length()).split("/", 2)[0];
                ClassNode owner = new ClassNode();
                new ClassReader(jar.getInputStream(entry).readAllBytes()).accept(owner, 0);
                for (MethodNode m : owner.methods) {
                    var terminal = throwing(m);
                    int index = 0;
                    for (AbstractInsnNode n : m.instructions) {
                        if (n instanceof JumpInsnNode j && n.getOpcode() != GOTO && n.getOpcode() != JSR) {
                            String kind = kind(j, terminal);
                            System.out.println(String.join("\t", version, owner.name, m.name, m.desc,
                                    Integer.toString(index), Integer.toString(j.getOpcode()), kind == null ? "other" : kind));
                        }
                        index++;
                    }
                }
            }
        }
    }
}
