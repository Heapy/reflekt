package io.heapy.reflekt.plugin.linkage

import io.heapy.reflekt.plugin.symbols.bridgePackages
import io.heapy.reflekt.plugin.path
import io.heapy.reflekt.plugin.recognition.*
import java.io.File

private val namespaces = listOf(Surface.KOTLIN.namespace, Surface.LITE.namespace)

private fun Signature.inScope(): Boolean {
    if (container == Surface.DSL.namespace) return true
    return namespaces.any { pkg ->
        container == pkg || container == "$pkg.full" || container == "$pkg.jvm" ||
            container.startsWith("$pkg.K") && receiver == container && !isOrdinaryMethod(pkg)
    }
}

private fun ApiSurface.declaration(source: Signature): Signature? =
    source.takeIf { it in signatures } ?: inherited(source).firstOrNull { it in signatures }

internal fun ApiSurface.validate(operation: ReflectionOperation): List<String> = buildList {
    val source = operation.signature
    val declaration = declaration(source)
    if (declaration == null) {
        add("Missing operation $source")
        return@buildList
    }
    val rule = operation.rule as? Rule.Helper ?: return@buildList
    val bridge = signatures.singleOrNull { it.container in bridgePackages && it.name == rule.function }
    val generics = when (rule.arguments) {
        TypeArguments.COPY -> source.typeParameters
        TypeArguments.RECEIVER -> genericArity[source.receiver]
        TypeArguments.ERASED_CAST -> 1
        TypeArguments.NARROW_RESULT -> 0
    }
    val result = when (rule.arguments) {
        TypeArguments.NARROW_RESULT -> ANY
        else -> source.result
    }
    if (bridge == null || bridge.form != Form.FUNCTION || bridge.receiver.isNotEmpty() ||
        bridge.parameters != listOf(source.receiver) + source.parameters ||
        bridge.typeParameters != generics || bridge.suspending != source.suspending || bridge.result != result) {
        add("Incompatible helper ${rule.function} for $source -> $bridge")
    } else {
        val expected = types(declaration).contract(rule.arguments)
        val actual = types(bridge).contract()
        if (expected != actual) add("Incompatible helper ${rule.function} for $source expected $expected, found $actual")
    }
}

internal fun ApiSurface.unregistered(registered: Set<Signature>): List<Signature> =
    signatures.filter { source ->
        source.inScope() && source !in registered && inherited(source).none { it in registered }
    }

private fun ApiSurface.inventory(version: String, entries: List<ReflectionOperation>) = buildString {
    appendLine("kotlin\toperation\ttypes\tpath\ttarget\tmodifier")
    for (entry in entries.sortedBy { it.key() }) {
        val target = when (val rule = entry.rule) {
            is Rule.Helper -> rule.function
            is Rule.ClassQuery -> rule.operation.name
            is Rule.Intrinsic -> rule.name
            else -> "-"
        }
        val modifier = (entry.rule as? Rule.ClassQuery)?.operation?.modifier ?: 0
        val contract = types(requireNotNull(declaration(entry.signature))).contract()
        appendLine(listOf(version, entry.key(), contract, entry.path(), target, modifier).joinToString("\t"))
    }
}

fun main(args: Array<String>) {
    val version = args.first()
    val output = File(args[1])
    val jars = args.drop(2).map(::File)
    for (name in listOf("kotlin-stdlib", "kotlin-reflect")) {
        check(jars.any { it.name == "$name-$version.jar" }) { "Expected $name $version in $jars" }
    }
    val surface = ApiSurface()
    for (jar in jars) surface.read(jar)
    val (major, minor, patch) = version.split('.').map { it.toInt() }
    val api = KotlinVersion(major, minor, patch)
    val entries = OperationRegistry.entries.filter { it.since == null || it.since <= api }
    val registered = entries.mapTo(mutableSetOf()) { it.signature }
    val issues = entries.flatMap { surface.validate(it) }.toMutableList()
    for (source in surface.unregistered(registered)) issues += "Unregistered $source"
    check(issues.isEmpty()) { "Registry violations for Kotlin $version:\n" + issues.joinToString("\n") }
    output.parentFile.mkdirs()
    output.writeText(surface.inventory(version, entries))
    println("Verified ${entries.size} operation signatures and their helpers against Kotlin $version and Lite")
}
