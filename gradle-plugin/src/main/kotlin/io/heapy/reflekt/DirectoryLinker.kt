package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import java.io.File
import java.security.MessageDigest
import org.objectweb.asm.*
import org.objectweb.asm.Opcodes.*

private val DIRECTORY = IndexFormat.DIRECTORY.replace('.', '/')
private val PRODUCER = IndexFormat.PRODUCER.replace('.', '/')
private const val PREFIX = "io/heapy/reflekt/generated"

/** Read the compiler's binary annotation without loading application classes in Gradle. */
private class Source(file: File) {
    val provider: String
    val names: List<String>

    init {
        val reader = ClassReader(file.readBytes())
        provider = reader.className
        var metadata: String? = null
        var format: Int? = null
        reader.accept(object : ClassVisitor(ASM9) {
            override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                if (descriptor != "L${IndexFormat.METADATA.replace('.', '/')};") return null
                return object : AnnotationVisitor(ASM9) {
                    override fun visit(name: String?, value: Any) {
                        if (name == "names") metadata = value as String
                        if (name == "format") format = value as Int
                    }
                }
            }
        }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        require(format == IndexFormat.VERSION) { IndexFormat.mismatch(provider, format) }
        names = requireNotNull(metadata) { "Missing names on $provider. Recompile the source set." }
            .lines().filter(String::isNotEmpty)
    }
}

/** Bound both switches well below the JVM method-size limit, including nested classes. */
internal fun linkDirectories(files: List<File>, output: File): List<String> {
    val directories = mutableListOf<String>()
    val group = mutableListOf<Source>()
    val names = HashSet<String>()
    var typeCount = 0
    fun flush() {
        if (group.isEmpty()) return
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(group.joinToString("\n") { it.provider }.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
        // Do not introduce the same package into unrelated applications on the module path.
        val name = "$PREFIX/d${hash.take(16)}/ReflektDirectory_${hash.drop(16)}"
        val target = output.resolve("$name.class")
        target.parentFile.mkdirs()
        target.writeBytes(directory(name, group))
        directories += name.replace('/', '.')
        group.clear()
        names.clear()
        typeCount = 0
    }
    for (file in files) {
        val source = Source(file)
        // A directory can select only one file per name. Keep competing files in service order
        // so lookup can try an earlier provider when the later declaration is unavailable.
        if (group.size >= 256 || typeCount + source.names.size > 1024 || source.names.any { it in names }) flush()
        group += source
        names.addAll(source.names)
        typeCount += source.names.size
    }
    flush()
    return directories
}

private fun directory(name: String, files: List<Source>): ByteArray {
    val writer = ClassWriter(ClassWriter.COMPUTE_FRAMES)
    writer.visit(V1_8, ACC_PUBLIC or ACC_FINAL or ACC_SUPER, name, null, DIRECTORY, null)
    fun method(method: String, descriptor: String, code: MethodVisitor.() -> Unit) {
        writer.visitMethod(ACC_PUBLIC, method, descriptor, null, null).apply {
            visitCode()
            code()
            visitMaxs(0, 0)
            visitEnd()
        }
    }
    method("<init>", "()V") {
        visitVarInsn(ALOAD, 0)
        visitLdcInsn(files.size)
        visitMethodInsn(INVOKESPECIAL, DIRECTORY, "<init>", "(I)V", false)
        visitInsn(RETURN)
    }
    method(IndexFormat.METHOD, "()I") {
        visitLdcInsn(IndexFormat.VERSION)
        visitInsn(IRETURN)
    }
    method("hasFixedNames", "()Z") {
        visitInsn(ICONST_1)
        visitInsn(IRETURN)
    }
    method("file", "(Ljava/lang/String;)I") {
        val byHash = files.flatMapIndexed { i, file -> file.names.map { it to i } }
            .groupBy { it.first.hashCode() }.toSortedMap()
        val miss = Label()
        val labels = Array(byHash.size) { Label() }
        visitVarInsn(ALOAD, 1)
        visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I", false)
        visitLookupSwitchInsn(miss, byHash.keys.toIntArray(), labels)
        for ((i, candidates) in byHash.values.withIndex()) {
            visitLabel(labels[i])
            for ((type, position) in candidates) {
                val next = Label()
                visitLdcInsn(type)
                visitVarInsn(ALOAD, 1)
                visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false)
                visitJumpInsn(IFEQ, next)
                visitLdcInsn(position)
                visitInsn(IRETURN)
                visitLabel(next)
            }
            visitJumpInsn(GOTO, miss)
        }
        visitLabel(miss)
        visitInsn(ICONST_M1)
        visitInsn(IRETURN)
    }
    method("provider", "(I)L$PRODUCER;") {
        val invalid = Label()
        val labels = Array(files.size) { Label() }
        visitVarInsn(ILOAD, 1)
        visitTableSwitchInsn(0, files.lastIndex, invalid, *labels)
        for ((i, file) in files.withIndex()) {
            visitLabel(labels[i])
            visitTypeInsn(NEW, file.provider)
            visitInsn(DUP)
            visitMethodInsn(INVOKESPECIAL, file.provider, "<init>", "()V", false)
            visitInsn(ARETURN)
        }
        visitLabel(invalid)
        visitTypeInsn(NEW, "java/lang/IndexOutOfBoundsException")
        visitInsn(DUP)
        visitMethodInsn(INVOKESPECIAL, "java/lang/IndexOutOfBoundsException", "<init>", "()V", false)
        visitInsn(ATHROW)
    }
    writer.visitEnd()
    return writer.toByteArray()
}
