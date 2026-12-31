import java.util.Set;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Synthetic bytecode for the shortcut, the actual empty test, and nearby nonmatching guards. */
public final class BranchPathsTest implements Opcodes {
    private static void test(int input, int test, int loop, int fast, int slow, boolean match) {
        var m = new MethodNode(ACC_STATIC, "scan", "(Ljava/lang/Iterable;Ljava/lang/Iterable;)Z", null, null);
        Label iterate = new Label(), done = new Label(), join = new Label();
        m.visitVarInsn(ALOAD, input);
        m.visitTypeInsn(INSTANCEOF, "java/util/Collection");
        m.visitJumpInsn(IFEQ, iterate);
        var guard = (JumpInsnNode)m.instructions.getLast();
        m.visitVarInsn(ALOAD, test);
        m.visitTypeInsn(CHECKCAST, "java/util/Collection");
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/Collection", "isEmpty", "()Z", true);
        m.visitJumpInsn(IFEQ, iterate);
        var empty = (JumpInsnNode)m.instructions.getLast();
        m.visitInsn(fast);
        m.visitJumpInsn(GOTO, join);
        m.visitLabel(iterate);
        m.visitVarInsn(ALOAD, loop);
        m.visitMethodInsn(INVOKEINTERFACE, "java/lang/Iterable", "iterator", "()Ljava/util/Iterator;", true);
        m.visitVarInsn(ASTORE, 2);
        m.visitVarInsn(ALOAD, 2);
        m.visitMethodInsn(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", true);
        m.visitJumpInsn(IFEQ, done);
        var hasNext = (JumpInsnNode)m.instructions.getLast();
        m.visitInsn(ICONST_1);
        m.visitJumpInsn(GOTO, join);
        m.visitLabel(done);
        m.visitInsn(slow);
        m.visitLabel(join);
        m.visitInsn(IRETURN);
        if (match != "empty_shortcut".equals(BranchPaths.kind(guard, Set.of())) ||
            BranchPaths.kind(empty, Set.of()) != null ||
            !"iterator".equals(BranchPaths.kind(hasNext, Set.of())))
            throw new AssertionError("Unexpected branch hint");
    }

    public static void main(String[] args) {
        test(0, 0, 0, ICONST_0, ICONST_0, true);
        test(0, 0, 0, ICONST_1, ICONST_1, true);
        test(0, 1, 0, ICONST_0, ICONST_0, false);
        test(1, 1, 0, ICONST_0, ICONST_0, false);
        test(0, 0, 0, ICONST_1, ICONST_0, false);
        test(0, 0, 0, ICONST_2, ICONST_2, false);
    }
}
