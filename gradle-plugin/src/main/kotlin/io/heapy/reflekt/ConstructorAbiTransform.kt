package io.heapy.reflekt

import java.util.zip.ZipFile
import kotlin.metadata.Visibility
import kotlin.metadata.declaresDefaultValue
import kotlin.metadata.jvm.KotlinClassMetadata
import kotlin.metadata.visibility
import org.gradle.api.Project
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.transform.*
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.ClasspathNormalizer
import org.gradle.api.tasks.TaskProvider
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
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

internal fun Project.trackConstructorAbi(compile: TaskProvider<KotlinCompile>, configuration: String) {
    val dependenciesOnPath = configurations.named(configuration)
    val external = dependenciesOnPath.map { it.constructorMarkers() }
    // KGP also puts associated compilation outputs on the classpath outside the configuration.
    val friends = objects.fileCollection()
    val associated = configurations.detachedConfiguration(dependencies.create(friends)).constructorMarkers()
    val direct = objects.fileCollection()
    val extra = configurations.detachedConfiguration(dependencies.create(direct)).constructorMarkers()
    val covered = files(dependenciesOnPath, friends, external, associated)
    compile.configure { task ->
        // A friend may list both its classes and their packaged JAR, even when the JAR task is disabled.
        friends.from(task.friendPaths.filter { it.isDirectory })
        task.libraries.from(external, associated)
        // A build can append libraries after this callback. The effective inputs
        // cannot feed their own classpath, so track only the uncovered ABI here.
        direct.from(task.libraries.minus(covered))
        task.inputs.files(extra).withPropertyName("reflektDirectConstructorAbi")
            .withNormalizer(ClasspathNormalizer::class.java)
    }
}

private fun Configuration.constructorMarkers() = incoming.artifactView { view ->
    view.attributes.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, ABI_TYPE)
}.files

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
            val fingerprint = signatures.fingerprint(reader) ?: return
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
    private var valueClass = false

    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
        if (descriptor == "Lkotlin/jvm/JvmInline;") valueClass = true
        return null
    }

    override fun visitMethod(
        access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?,
    ): MethodVisitor? {
        // A public Kotlin constructor taking a value class can have only synthetic
        // public bridges. Use JVM visibility solely to skip unambiguous classes.
        if (name == "<init>") {
            if (access and Opcodes.ACC_PRIVATE != 0) hidden = true
            if (access and Opcodes.ACC_PUBLIC != 0) visible = true
        }
        return null
    }

    fun fingerprint(reader: ClassReader): String? {
        // A value class can expose Kotlin constructors via static factories and only a private JVM <init>.
        if (!valueClass && (!visible || !hidden)) return null
        val metadata = ConstructorMetadata()
        reader.accept(metadata, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        return metadata.fingerprint()
    }
}

private class ConstructorMetadata : ClassVisitor(Opcodes.ASM9) {
    private var version: IntArray? = null
    private var kind = 1
    private val data = mutableListOf<String>()
    private val names = mutableListOf<String>()

    override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
        if (descriptor != "Lkotlin/Metadata;") return null
        return object : AnnotationVisitor(Opcodes.ASM9) {
            override fun visit(name: String, value: Any) {
                when (name) {
                    "mv" -> version = value as IntArray
                    "k" -> kind = value as Int
                }
            }

            override fun visitArray(name: String): AnnotationVisitor? {
                val parts = when (name) {
                    "d1" -> data
                    "d2" -> names
                    else -> return null
                }
                return object : AnnotationVisitor(Opcodes.ASM9) {
                    override fun visit(name: String?, value: Any) { parts += value as String }
                }
            }
        }
    }

    fun fingerprint(): String? {
        if (kind != 1 || data.isEmpty()) return null
        val header = Metadata(metadataVersion = version ?: return null, data1 = data.toTypedArray(), data2 = names.toTypedArray())
        val metadata = try {
            KotlinClassMetadata.readLenient(header) as? KotlinClassMetadata.Class ?: return null
        } catch (_: IllegalArgumentException) {
            // Obfuscated dependencies can retain unreadable metadata. Invalidate conservatively.
            return constructorAbiClass(data.toString() + names)
        }
        val constructors = metadata.kmClass.constructors
        if (constructors.none { it.visibility == Visibility.PUBLIC }) return null
        // Only hidden candidates with no required arguments can change createInstance.
        val hidden = constructors.count { ctor ->
            ctor.visibility != Visibility.PUBLIC && ctor.valueParameters.all { it.declaresDefaultValue }
        }
        return if (hidden == 0) null else hidden.toString()
    }
}
