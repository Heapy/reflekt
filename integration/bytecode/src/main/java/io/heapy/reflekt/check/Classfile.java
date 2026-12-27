package io.heapy.reflekt.check;

import org.objectweb.asm.ClassReader;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Raw Code lengths and constant pool slots, before ASM expands jumps or normalizes frames. */
final class Classfile {
    record Method(String name, String descriptor, int access, int bytes) {}

    private final ClassReader reader;
    private final char[] chars;

    Classfile(ClassReader reader) {
        this.reader = reader;
        this.chars = new char[reader.getMaxStringLength()];
    }

    int poolSlots() {
        // Long and double constants consume two slots. Slot zero is reserved.
        return reader.getItemCount() - 1;
    }

    List<Method> methods() {
        var result = new ArrayList<Method>();
        int position = reader.header + 8 + 2 * reader.getInterfaces().length;
        for (int section = 0; section < 2; section++) {
            // Fields and methods have the same header and attribute layout.
            int count = reader.readUnsignedShort(position);
            position += 2;
            for (int i = 0; i < count; i++) {
                int header = position;
                int attributes = reader.readUnsignedShort(position + 6);
                position += 8;
                int bytes = 0;
                for (int j = 0; j < attributes; j++) {
                    if ("Code".equals(reader.readUTF8(position, chars))) {
                        // Skip name, length, max_stack and max_locals.
                        bytes = reader.readInt(position + 10);
                    }
                    position += 6 + reader.readInt(position + 2);
                }
                if (section == 1) {
                    result.add(new Method(reader.readUTF8(header + 2, chars), reader.readUTF8(header + 4, chars),
                            reader.readUnsignedShort(header), bytes));
                }
            }
        }
        return result;
    }

    void rejectCompilerApi(byte[] bytes) throws IOException {
        // Include signatures, annotations, method handles, bootstrap arguments and class literals.
        for (int i = 1; i <= poolSlots(); i++) {
            int offset = reader.getItem(i);
            if (offset == 0 || reader.readByte(offset - 1) != 1) continue; // CONSTANT_Utf8
            var data = new DataInputStream(new ByteArrayInputStream(bytes, offset, bytes.length - offset));
            String value = data.readUTF();
            if (value.contains("org/jetbrains/kotlin/") || value.contains("org.jetbrains.kotlin.")) {
                throw new IllegalStateException(reader.getClassName() + " references compiler API: " + value);
            }
        }
    }
}
