package io.heapy.reflekt

import io.heapy.reflekt.contract.IndexFormat
import java.util.zip.ZipFile
import javax.lang.model.SourceVersion
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.objectweb.asm.*
import org.objectweb.asm.Opcodes.*

private val INDEX = IndexFormat.PRODUCER.replace('.', '/')
private const val MAIN = "([Ljava/lang/String;)V"
private const val NO_ARGS = "()V"

/** Read the JVM entry point, including synthetic bridges for no-argument and suspend Kotlin main. */
private class MainMethod(bytes: ByteArray) : ClassVisitor(ASM9) {
    var descriptor: String? = null
        private set
    val isInterface: Boolean
    val isPublic: Boolean

    init {
        val reader = ClassReader(bytes)
        isInterface = reader.access and ACC_INTERFACE != 0
        isPublic = reader.access and ACC_PUBLIC != 0
        reader.accept(this, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    }

    override fun visitMethod(
        access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
    ): MethodVisitor? {
        val required = ACC_PUBLIC or ACC_STATIC
        if (name == "main" && (access and required) == required &&
            (descriptor == MAIN || descriptor == NO_ARGS && this.descriptor == null)) {
            this.descriptor = descriptor
        }
        return null
    }
}

/** Link the providers of a final application without loading user code. */
@CacheableTask
public abstract class GenerateBootstrap : DefaultTask() {
    @get:Input public abstract val entryPoint: Property<String>
    @get:Classpath public abstract val runtime: ConfigurableFileCollection
    @get:OutputDirectory public abstract val destination: DirectoryProperty

    @TaskAction public fun generate() {
        val service = IndexFormat.SERVICE
        val providers = linkedSetOf<String>()
        val entry = entryPoint.get()
        require(SourceVersion.isName(entry)) { "Invalid Reflekt entry point $entry" }
        val internal = entry.replace('.', '/')
        val path = "$internal.class"
        var main: MainMethod? = null
        for (root in runtime.files) {
            val lines = when {
                root.isDirectory -> {
                    if (root.resolve(IndexFormat.LEGACY_SERVICE).isFile) throw IndexFormat.legacy(root.path)
                    if (main == null) root.resolve(path).takeIf { it.isFile }?.let { main = MainMethod(it.readBytes()) }
                    root.resolve(service).takeIf { it.isFile }?.readLines()
                }
                // The JVM accepts archives on the classpath regardless of their suffix.
                root.isFile -> ZipFile(root).use { zip ->
                    if (zip.getEntry(IndexFormat.LEGACY_SERVICE) != null) throw IndexFormat.legacy(root.path)
                    if (main == null) zip.getEntry(path)?.let { main = MainMethod(zip.getInputStream(it).readBytes()) }
                    zip.getEntry(service)?.let { zip.getInputStream(it).bufferedReader().use { reader -> reader.readLines() } }
                }
                else -> null
            }
            lines.orEmpty().map { it.substringBefore('#').trim() }.filter(String::isNotEmpty).forEach {
                require(SourceVersion.isName(it)) { "Invalid Reflekt provider name in $root" }
                providers += it.replace('.', '/')
            }
        }
        val target = requireNotNull(main) { "Reflekt entry point $entry is missing from the runtime classpath" }
        // ReflektBootstrap is in the unnamed package.
        require(target.isPublic || '.' !in entry) { "Reflekt entry point $entry must be public" }
        val descriptor = requireNotNull(target.descriptor) { "$entry needs a public static main(String[]) or main()" }
        val file = destination.file("ReflektBootstrap.class").get().asFile
        file.parentFile.mkdirs()
        file.writeBytes(bootstrap(internal, descriptor, target.isInterface, providers))
    }
}

private fun bootstrap(entry: String, descriptor: String, isInterface: Boolean, providers: Set<String>): ByteArray {
    val writer = ClassWriter(ClassWriter.COMPUTE_MAXS)
    writer.visit(V17, ACC_PUBLIC or ACC_FINAL or ACC_SUPER, "ReflektBootstrap", null, "java/lang/Object", null)
    with(writer.visitMethod(ACC_PUBLIC or ACC_STATIC, "main", MAIN, null, null)) {
        visitCode()
        visitLdcInsn(providers.size)
        visitTypeInsn(ANEWARRAY, INDEX)
        providers.forEachIndexed { index, name ->
            visitInsn(DUP)
            visitLdcInsn(index)
            visitTypeInsn(NEW, name)
            visitInsn(DUP)
            visitMethodInsn(INVOKESPECIAL, name, "<init>", NO_ARGS, false)
            visitInsn(AASTORE)
        }
        visitMethodInsn(INVOKESTATIC, "io/heapy/reflekt/index/IndexKt", "installReflektIndex", "([L$INDEX;)V", false)
        if (descriptor == MAIN) visitVarInsn(ALOAD, 0)
        visitMethodInsn(INVOKESTATIC, entry, "main", descriptor, isInterface)
        visitInsn(RETURN)
        visitMaxs(0, 0)
        visitEnd()
    }
    writer.visitEnd()
    return writer.toByteArray()
}
