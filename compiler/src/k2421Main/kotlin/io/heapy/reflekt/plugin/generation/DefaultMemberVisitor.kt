package io.heapy.reflekt.plugin.generation

import org.jetbrains.kotlin.load.kotlin.KotlinJvmBinaryClass
import org.jetbrains.kotlin.name.Name

internal actual fun KotlinJvmBinaryClass.visitDefaultMembers(
    method: (Name) -> KotlinJvmBinaryClass.MethodAnnotationVisitor?,
) {
    visitMembers(object : KotlinJvmBinaryClass.MemberVisitor {
        override fun visitMethod(name: Name, desc: String) = method(name)
        override fun visitField(name: Name, desc: String, initializer: Any?) = null
    }, null)
}
