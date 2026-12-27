package io.heapy.reflekt.plugin.linkage

import io.heapy.reflekt.plugin.bridgePackages
import io.heapy.reflekt.plugin.recognition.*
import java.io.File
import java.util.zip.ZipFile
import kotlin.metadata.*
import kotlin.metadata.jvm.KotlinClassMetadata
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode

private val namespaces = listOf(Surface.KOTLIN.namespace, Surface.LITE.namespace)
private val packages = namespaces.flatMap { listOf(it, "$it.full", "$it.jvm") } + bridgePackages + "io.heapy.reflekt"

/** Reconstruct the signatures seen by IR from the requested JARs, without loading their classes. */
internal class ApiSurface {
    val signatures = mutableSetOf<Signature>()
    val supertypes = mutableMapOf<String, List<String>>()
    val genericArity = mutableMapOf<String, Int>()

    fun read(archive: File) {
        ZipFile(archive).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".class")) continue
                val pkg = entry.name.substringBeforeLast('/').replace('/', '.')
                if (pkg !in packages) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                when (val header = metadata(bytes)) {
                    is KotlinClassMetadata.Class -> {
                        val type = header.kmClass
                        if (type.visibility != Visibility.PUBLIC) continue
                        val owner = type.name.replace('/', '.')
                        supertypes[owner] = type.supertypes.map { it.classifierName() }
                        genericArity[owner] = type.typeParameters.size
                        members(type, owner, owner)
                    }
                    is KotlinClassMetadata.FileFacade -> members(header.kmPackage, pkg)
                    is KotlinClassMetadata.MultiFileClassPart -> members(header.kmPackage, pkg)
                    else -> Unit
                }
            }
        }
    }

    private fun members(container: KmDeclarationContainer, owner: String, dispatch: String = "") {
        for (fn in container.functions) {
            if (fn.visibility != Visibility.PUBLIC || fn.kind == MemberKind.SYNTHESIZED) continue
            signatures += Signature(owner, fn.receiverParameterType?.classifierName() ?: dispatch, fn.name,
                Form.FUNCTION, fn.returnType.classifierName(), fn.typeParameters.size, fn.valueParameters.map {
                    it.type.classifierName() + if (it.varargElementType == null) "" else "..."
                }, fn.isSuspend)
        }
        for (prop in container.properties) {
            if (prop.visibility != Visibility.PUBLIC) continue
            val getter = Signature(owner, prop.receiverParameterType?.classifierName() ?: dispatch,
                prop.name, Form.GET, prop.returnType.classifierName(), prop.typeParameters.size)
            signatures += getter
            if (prop.setter?.visibility == Visibility.PUBLIC) {
                signatures += getter.copy(form = Form.SET, result = UNIT, parameters = listOf(getter.result))
            }
        }
    }

    fun inherited(signature: Signature): Sequence<Signature> = sequence {
        if (signature.container == signature.receiver) {
            for (parent in supertypes[signature.container].orEmpty()) {
                val base = signature.copy(container = parent, receiver = parent)
                yield(base)
                yieldAll(inherited(base))
            }
        }
    }
}

private fun KmType.classifierName() = when (val id = classifier) {
    is KmClassifier.Class -> id.name.replace('/', '.')
    is KmClassifier.TypeAlias -> id.name.replace('/', '.')
    is KmClassifier.TypeParameter -> "*"
}

private fun metadata(bytes: ByteArray): KotlinClassMetadata? {
    val node = ClassNode()
    ClassReader(bytes).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
    val fields = node.visibleAnnotations?.singleOrNull { it.desc == "Lkotlin/Metadata;" }
        ?.values?.chunked(2)?.associate { it[0] to it[1] } ?: return null
    fun strings(key: String) = (fields[key] as? List<*>).orEmpty().map { it as String }.toTypedArray()
    return KotlinClassMetadata.readLenient(Metadata(
        kind = fields["k"] as? Int ?: 1,
        metadataVersion = (fields.getValue("mv") as List<*>).map { it as Int }.toIntArray(),
        data1 = strings("d1"), data2 = strings("d2"),
        extraInt = fields["xi"] as? Int ?: 0, extraString = fields["xs"] as? String ?: "",
        packageName = fields["pn"] as? String ?: "",
    ))
}
