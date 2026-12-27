package io.heapy.reflekt.check;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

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
