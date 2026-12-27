package io.heapy.reflekt.plugin

import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.plugin.recognition.*
import java.io.File

private fun String.shortType(): String = when (this) {
    VARARGS -> "vararg Any?"
    "*" -> "T"
    else -> when {
        startsWith("kotlin.reflect.K") -> removePrefix("kotlin.reflect.")
        startsWith("kotlinx.reflect.lite.K") -> removePrefix("kotlinx.reflect.lite.")
        else -> substringAfterLast('.')
    }
}

private fun Signature.display(): String = buildString {
    if (suspending) append("suspend ")
    if (form == Form.SET) append("set ")
    if (receiver.isNotEmpty()) append(receiver.shortType()).append('.')
    append(name)
    if (typeParameters > 0) append((1..typeParameters).joinToString(", ", "&lt;", "&gt;") { if (it == 1) "T" else "F" })
    if (form != Form.GET) append(parameters.joinToString(", ", "(", ")") { it.shortType() })
    if (container == Surface.KOTLIN.namespace) append(" · stdlib")
}

internal fun ReflectionOperation.path() = when (rule) {
    is Rule.ClassQuery -> when {
        surface == Surface.LITE -> if (rule.operation.modifier != 0 || rule.operation == ClassOperation.VISIBILITY)
            "Literal or adapter" else "Adapter"
        rule.operation == ClassOperation.STATIC_FUNCTIONS || rule.operation == ClassOperation.STATIC_PROPERTIES -> "Index"
        else -> "Literal or index"
    }
    Rule.Catalog -> "Catalog"
    Rule.Adapter -> if (surface == Surface.DSL) "Index" else "Adapter"
    Rule.Standard -> "Standard API"
    Rule.Unsupported -> "Platform"
    is Rule.Callable -> "Index"
    is Rule.Intrinsic -> when {
        rule == Rule.Intrinsic.CONSTRUCTOR -> "Literal or index"
        surface == Surface.LITE -> "Literal or adapter"
        else -> "Literal or standard API"
    }
    is Rule.Helper -> when {
        surface == Surface.LITE -> "Adapter"
        rule.literal != null -> "Literal or runtime"
        else -> "Runtime"
    }
}

fun main(args: Array<String>) {
    val rows = OperationRegistry.entries.sortedWith(compareBy({ it.surface.ordinal }, { it.signature.display() }))
    val table = rows.joinToString("\n") { entry ->
        val api = when (entry.surface) {
            Surface.KOTLIN -> "Kotlin"
            Surface.LITE -> "Lite"
            Surface.DSL -> "Reflekt"
            Surface.JAVA -> "Java"
        }
        val since = entry.since?.let { " · Kotlin ${it.major}.${it.minor}+" }.orEmpty()
        "<tr data-operation=\"${entry.key()}\"><td>$api</td><td><code>${entry.signature.display()}</code></td><td>${entry.path()}$since</td></tr>"
    }
    val template = File(args[0]).readText()
    val marker = "<!-- operations -->"
    check(marker in template && rows.isNotEmpty())
    check(rows.distinctBy { it.surface to it.signature.display() }.size == rows.size)
    val downloads = args.drop(2).joinToString(" · ") { version ->
        "<a href=\"operations-$version.tsv\" download>Kotlin $version</a>"
    }
    File(args[1]).apply {
        parentFile.mkdirs()
        writeText(template.replace(marker, table).replace("<!-- versions -->", downloads))
    }
}
