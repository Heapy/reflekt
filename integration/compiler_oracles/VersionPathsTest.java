import java.util.*;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Synthetic control flow tests using the same shaded ASM as the scanner. */
public final class VersionPathsTest implements Opcodes {
    private static final VersionPaths.Key FLAG = new VersionPaths.Key("G", "flag", "()Z");
    private static final VersionPaths.Key HELPER = new VersionPaths.Key("G", "helper", "()Z");

    private static MethodNode branch(int jump, boolean alternate, boolean handler) {
        var m = new MethodNode(ACC_STATIC, "use", "()Z", null, null);
        Label start = new Label(), check = new Label(), target = new Label();
        m.visitLabel(start);
        if (alternate) {
            m.visitInsn(ICONST_1);
            m.visitInsn(ICONST_0);
            m.visitJumpInsn(IFEQ, check);
            m.visitInsn(POP);
        }
        m.visitMethodInsn(INVOKESTATIC, "G", "flag", "()Z", false);
        if (alternate) m.visitLabel(check);
        m.visitJumpInsn(jump, target);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitLabel(target);
        m.visitMethodInsn(INVOKESTATIC, "G", "helper", "()Z", false);
        m.visitInsn(IRETURN);
        if (handler) m.visitTryCatchBlock(start, target, target, null);
        return m;
    }

    private static boolean gated(ClassNode owner) {
        var payload = new VersionPaths.Payload();
        payload.add(owner);
        payload.analyze(Map.of(FLAG, 0));
        return payload.gated.contains(HELPER);
    }

    private static void recursion() {
        var owner = new ClassNode();
        owner.access = ACC_FINAL;
        owner.name = "G";
        owner.superName = "java/lang/Object";
        var entry = branch(IFNE, false, false);
        entry.access = 0;
        var call = entry.instructions.getLast().getPrevious();
        entry.instructions.insertBefore(call, new VarInsnNode(ALOAD, 0));
        entry.instructions.set(call, new MethodInsnNode(INVOKEVIRTUAL, "G", "helper", "()Z", false));
        var helper = new MethodNode(0, "helper", "()Z", null, null);
        helper.visitVarInsn(ALOAD, 0);
        helper.visitMethodInsn(INVOKEVIRTUAL, "G", "helper", "()Z", false);
        helper.visitInsn(IRETURN);
        owner.methods.addAll(List.of(entry, helper));
        if (!gated(owner)) throw new AssertionError("Recursive call behind a guard");
        owner.interfaces.add("Callback");
        if (gated(owner)) throw new AssertionError("Interface dispatch");
        owner.interfaces.clear();
        owner.superName = "Parent";
        if (gated(owner)) throw new AssertionError("Parent dispatch");
        owner.superName = "java/lang/Object";
        owner.access = 0;
        if (gated(owner)) throw new AssertionError("Non-final owner");
        owner.access = ACC_FINAL;
        var other = new MethodNode(0, "other", "()Z", null, null);
        other.visitVarInsn(ALOAD, 0);
        other.visitMethodInsn(INVOKEVIRTUAL, "G", "helper", "()Z", false);
        other.visitInsn(IRETURN);
        owner.methods.add(other);
        if (gated(owner)) throw new AssertionError("Unguarded entry");
        owner.methods.remove(other);
        owner.methods.remove(entry);
        if (gated(owner)) throw new AssertionError("Unconnected cycle");
    }

    private static String callback(ClassNode owner) {
        return receiverPath(owner, "onResult");
    }

    private static String receiverPath(ClassNode owner, String name) {
        var payload = new VersionPaths.Payload();
        payload.add(owner);
        payload.analyze(Map.of(FLAG, 0));
        return payload.classify(new VersionPaths.Key("G", name, "()Z"), 0, ICONST_1);
    }

    private static void receivers() {
        var owner = new ClassNode();
        owner.name = "G";
        owner.access = ACC_FINAL;
        owner.superName = "java/lang/Object";
        owner.interfaces.add("ExternalCallback");
        var callback = new MethodNode(0, "onResult", "()Z", null, null);
        callback.visitInsn(ICONST_1);
        callback.visitInsn(IRETURN);
        var entry = branch(IFNE, false, false);
        owner.methods.addAll(List.of(entry, callback));
        if (!callback(owner).equals("open")) throw new AssertionError("Missing constructor evidence");
        var allocation = new TypeInsnNode(NEW, "G");
        var initialize = new MethodInsnNode(INVOKESPECIAL, "G", "<init>", "()V", false);
        var use = entry.instructions.getLast().getPrevious();
        entry.instructions.insertBefore(use, allocation);
        if (!callback(owner).equals("open")) throw new AssertionError("Missing initialization");
        entry.instructions.insertBefore(use, initialize);
        if (!callback(owner).equals("guarded_receiver")) throw new AssertionError("Hidden construction");
        callback.access = ACC_STATIC;
        if (!callback(owner).equals("no_direct_caller")) throw new AssertionError("Static entry");
        callback.access = 0;
        owner.access |= ACC_PUBLIC;
        if (!callback(owner).equals("open")) throw new AssertionError("Public receiver");
        owner.access = 0;
        if (!callback(owner).equals("open")) throw new AssertionError("Non-final receiver");
        owner.access = ACC_FINAL;
        owner.interfaces.add("java/io/Serializable");
        if (!callback(owner).equals("open")) throw new AssertionError("Deserialization");
        owner.interfaces.remove("java/io/Serializable");
        for (var escape : List.of(
                new TypeInsnNode(NEW, "G"),
                new MethodInsnNode(INVOKESPECIAL, "G", "<init>", "(I)V", false),
                new LdcInsnNode(Type.getObjectType("G")),
                new LdcInsnNode(new Handle(H_NEWINVOKESPECIAL, "G", "<init>", "()V", false)))) {
            entry.instructions.insert(escape);
            if (!callback(owner).equals("open")) throw new AssertionError("Receiver escape " + escape);
            entry.instructions.remove(escape);
        }
        if (!callback(owner).equals("guarded_receiver")) throw new AssertionError("Independent analyses");
        var detail = new MethodNode(ACC_STATIC, "detail", "()Z", null, null);
        detail.visitInsn(ICONST_1);
        detail.visitInsn(IRETURN);
        owner.methods.add(detail);
        var call = new MethodInsnNode(INVOKESTATIC, "G", "detail", "()Z", false);
        callback.instructions.insert(callback.instructions.getFirst(), call);
        callback.instructions.insert(call, new InsnNode(POP));
        if (!receiverPath(owner, "detail").equals("guarded_receiver")) throw new AssertionError("Callback helper");
        entry.instructions.insert(new MethodInsnNode(INVOKESTATIC, "G", "detail", "()Z", false));
        if (!receiverPath(owner, "detail").equals("open")) throw new AssertionError("Independent helper use");
    }

    public static void main(String[] args) {
        recursion();
        receivers();
        for (int value : List.of(0, 1)) for (int jump : List.of(IFEQ, IFNE)) {
            var m = branch(jump, false, false);
            var lost = VersionPaths.skipped(m, Map.of(FLAG, value));
            boolean takes = (value == 0) == (jump == IFEQ);
            if (lost.contains(m.instructions.get(3)) != takes || lost.contains(m.instructions.getLast()) == takes)
                throw new AssertionError(jump + " with " + value);
        }
        for (boolean other : List.of(false, true)) {
            var m = branch(IFNE, other, !other);
            m.visitInsn(RETURN); // already unreachable
            if (!VersionPaths.skipped(m, Map.of(FLAG, 0)).isEmpty() || !VersionPaths.skipped(m, Map.of()).isEmpty())
                throw new AssertionError("Extra entry or already dead");
        }
        var owner = new ClassNode();
        owner.access = ACC_FINAL;
        owner.name = "G";
        var use = branch(IFNE, false, false);
        var helper = new MethodNode(ACC_STATIC, "helper", "()Z", null, null);
        helper.visitInsn(ICONST_1);
        helper.visitInsn(IRETURN);
        owner.methods.addAll(List.of(use, helper));
        if (!gated(owner)) throw new AssertionError("Only direct call guarded");
        use.instructions.insert(new LdcInsnNode(new Handle(H_INVOKESTATIC, "G", "helper", "()Z", false)));
        if (gated(owner)) throw new AssertionError("Handle escapes");
    }
}
