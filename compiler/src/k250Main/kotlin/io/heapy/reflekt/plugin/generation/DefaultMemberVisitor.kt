package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name

internal actual val lookupJvmMethodAnnotations: Boolean get() = true
internal actual val internalEnumEntriesGetter: Boolean get() = true

internal actual fun KotlinJvmBinaryClass.visitBinaryMethods(
    method: (Name, String) -> KotlinJvmBinaryClass.MethodAnnotationVisitor?,
) {
    visitMembers(object : KotlinJvmBinaryClass.MemberVisitor {
        override fun visitMethod(name: Name, desc: String, exceptions: List<ClassId>) = method(name, desc)
        override fun visitField(name: Name, desc: String, initializer: Any?) = null
    }, null)
}
