package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.name.Name

internal actual val lookupJvmMethodAnnotations: Boolean get() = false
internal actual val internalEnumEntriesGetter: Boolean get() = false

internal actual fun KotlinJvmBinaryClass.visitBinaryMethods(
    method: (Name, String) -> KotlinJvmBinaryClass.MethodAnnotationVisitor?,
) {
    visitMembers(object : KotlinJvmBinaryClass.MemberVisitor {
        override fun visitMethod(name: Name, desc: String) = method(name, desc)
        override fun visitField(name: Name, desc: String, initializer: Any?) = null
    }, null)
}
