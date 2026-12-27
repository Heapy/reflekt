package io.heapy.reflekt

import java.util.zip.ZipFile
import org.gradle.api.Project
import org.gradle.api.artifacts.transform.*
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.objectweb.asm.*

private const val ABI_TYPE = "reflekt-constructor-abi"

internal fun Project.registerConstructorAbi() {
    val type = ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE
    for (input in listOf("jar", "java-classes-directory", "directory")) {
        dependencies.registerTransform(ConstructorAbi::class.java) {
            it.from.attribute(type, input)
            it.to.attribute(type, ABI_TYPE)
        }
    }
}

internal fun Project.constructorAbi(configuration: String) = configurations.named(configuration).map { source ->
    source.incoming.artifactView { view ->
        view.attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ABI_TYPE)
    }.files
}

/** K2 drops private constructors from its classpath ABI. Keep their shape in a compile-only snapshot. */
@CacheableTransform
internal abstract class ConstructorAbi : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:Classpath
    abstract val source: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val input = source.get().asFile
        val directory by lazy { outputs.dir("classes") }
        fun candidate(path: String) = path.endsWith(".class") && !path.startsWith("kotlin/") &&
            !path.startsWith("META-INF/") && !path.endsWith("module-info.class")
        fun inspect(bytes: ByteArray) {
            val reader = ClassReader(bytes)
            if (reader.access and Opcodes.ACC_PUBLIC == 0 || reader.access and Opcodes.ACC_INTERFACE != 0) return
            val signatures = ConstructorSignatures()
            reader.accept(signatures, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            val fingerprint = signatures.fingerprint() ?: return
            val marker = CONSTRUCTOR_ABI_PACKAGE.replace('.', '/') + "/" + constructorAbiClass(reader.className)
            val writer = ClassWriter(0)
            writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, marker, null, "java/lang/Object", null)
            writer.visitField(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC or Opcodes.ACC_FINAL,
                "shape_$fingerprint", "I", null, 0).visitEnd()
            writer.visitEnd()
            val output = directory.resolve("$marker.class")
            output.parentFile.mkdirs()
            output.writeBytes(writer.toByteArray())
        }
        if (input.isDirectory) {
            input.walkTopDown().filter { it.isFile && candidate(it.relativeTo(input).invariantSeparatorsPath) }
                .forEach { inspect(it.readBytes()) }
        } else {
            ZipFile(input).use { jar ->
                jar.entries().asSequence().filter { candidate(it.name) }.forEach { entry ->
                    jar.getInputStream(entry).use { inspect(it.readBytes()) }
                }
            }
        }
    }
}

private class ConstructorSignatures : ClassVisitor(Opcodes.ASM9) {
    private var visible = false
    private var hidden = false
    private var metadata: StringBuilder? = null

    override fun visitMethod(
        access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
    ): MethodVisitor? {
        if (name == "<init>") {
            if (access and Opcodes.ACC_PRIVATE != 0) hidden = true
            if (access and (Opcodes.ACC_PUBLIC or Opcodes.ACC_SYNTHETIC) == Opcodes.ACC_PUBLIC) visible = true
        }
        return null
    }

    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
        if (descriptor != "Lkotlin/Metadata;") return null
        return object : AnnotationVisitor(Opcodes.ASM9) {
            override fun visitArray(name: String): AnnotationVisitor? {
                if (name != "d1" && name != "d2") return null
                val content = metadata ?: StringBuilder().also { metadata = it }
                return object : AnnotationVisitor(Opcodes.ASM9) {
                    override fun visit(name: String?, value: Any) { content.append(value) }
                }
            }
        }
    }

    fun fingerprint() = if (visible && hidden) metadata?.let { constructorAbiClass(it.toString()) } else null
}
