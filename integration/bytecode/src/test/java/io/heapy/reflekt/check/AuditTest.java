package io.heapy.reflekt.check;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

final class AuditTest {
    private static ClassWriter specimen(int bytes) {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "specimen/Foo", null, "java/lang/Object", null);
        writer.newConst(77L); // Two constant pool slots.
        writer.visitField(ACC_PRIVATE, "field", "I", null, null).visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "target", "()V", null, null);
        method.visitCode();
        for (int i = 1; i < bytes; i++) method.visitInsn(NOP);
        method.visitInsn(RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        return writer;
    }

    @Test void exactCodeLengthAtWarningBoundary() {
        for (int expected : new int[] {49151, 49152, 49153}) {
            var bytes = specimen(expected).toByteArray();
            var methods = new Classfile(new ClassReader(bytes)).methods();
            assertEquals(1, methods.size());
            assertEquals(expected, methods.get(0).bytes());
        }
    }

    @Test void exactPoolSizeAtWarningBoundary() {
        var writer = specimen(1);
        int start = new ClassReader(writer.toByteArray()).getItemCount() - 1;
        for (int n = start; n < 49999; n++) writer.newUTF8("constant" + n);
        for (int expected = 49999; expected <= 50001; expected++) {
            var bytes = writer.toByteArray();
            assertEquals(expected, new Classfile(new ClassReader(bytes)).poolSlots());
            writer.newUTF8("constant" + expected);
        }
    }

    @Test void genericOnlyCompilerTypeCannotEscapeTheArtifactCheck() {
        var writer = specimen(1);
        writer.visitField(ACC_PRIVATE, "types", "Ljava/util/List;",
                "Ljava/util/List<Lorg/jetbrains/kotlin/ir/IrElement;>;", null).visitEnd();
        var bytes = writer.toByteArray();
        var shape = new Classfile(new ClassReader(bytes));
        var error = assertThrows(IllegalStateException.class, () -> shape.rejectCompilerApi(bytes));
        assertTrue(error.getMessage().contains("IrElement"));
    }

    // ASM recomputes frames from instructions. Only the JVM verifies the stored StackMapTable.
    private static void branch(int frame) {
        var writer = specimen(1);
        var init = writer.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        init.visitCode();
        init.visitInsn(ACONST_NULL);
        init.visitInsn(ATHROW);
        init.visitMaxs(1, 0);
        init.visitEnd();
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "unused", "(Z)V", null, null);
        var done = new Label();
        method.visitCode();
        method.visitVarInsn(ILOAD, 0);
        method.visitJumpInsn(IFEQ, done);
        method.visitInsn(RETURN);
        method.visitLabel(done);
        if (frame == F_SAME) method.visitFrame(F_SAME, 0, null, 0, null);
        if (frame == F_SAME1) method.visitFrame(F_SAME1, 0, null, 1, new Object[]{INTEGER});
        method.visitInsn(RETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        var bytes = writer.toByteArray();
        ClassLoader loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (!name.equals("specimen.Foo")) throw new ClassNotFoundException(name);
                return defineClass(name, bytes, 0, bytes.length);
            }
        };
        Audit.consumer(new ClassReader(bytes), loader);
    }

    @Test void missingFrameInUncalledMethodIsFatal() {
        assertThrows(VerifyError.class, () -> branch(-1));
    }

    @Test void wrongStoredStackIsFatal() {
        assertThrows(VerifyError.class, () -> branch(F_SAME1));
    }

    @Test void verificationDoesNotInitializeTheClass() {
        branch(F_SAME);
    }

    @Test void analyzerDiagnosticsAreFatal() {
        var writer = specimen(1);
        var broken = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "broken", "()I", null, null);
        broken.visitCode();
        broken.visitInsn(ACONST_NULL);
        broken.visitInsn(IRETURN);
        broken.visitMaxs(1, 0);
        broken.visitEnd();
        var reader = new ClassReader(writer.toByteArray());
        var error = assertThrows(IllegalStateException.class, () -> Audit.consumer(reader, getClass().getClassLoader()));
        assertTrue(error.getMessage().contains("AnalyzerException"));
    }
}
