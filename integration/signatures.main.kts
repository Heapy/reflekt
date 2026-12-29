#!/usr/bin/env kotlinr

/** Generate a batch with kotlinr integration/signatures.main.kts generate <directory> <seed> <count>. */
import java.io.File
import java.util.Random

enum class Argument(val type: String) {
    PLAIN("String"), ARRAY("Array<String>"), PROJECTED("Array<out String>")
}

data class Recipe(
    val ordinal: Int,
    val java: Boolean,
    val relay: Boolean,
    val rank: Int,
    val argument: Argument,
    val generic: Boolean,
    val spread: Boolean,
    val overload: Boolean = true,
    val nullability: Boolean = false,
) {
    init {
        require(ordinal >= 0 && rank in 0..2 && (!spread || rank > 0))
    }

    val id get() = "p$ordinal"

    fun encode() = listOf(ordinal, java, relay, rank, argument, generic, spread, overload, nullability).joinToString(",")

    fun features() = listOf("java=$java", "relay=$relay", "rank=$rank", "argument=$argument",
        "generic=$generic", "spread=$spread", "array=$java/$rank/$generic", "substitution=$argument/$relay/$java")

    fun simpler() = buildList {
        if (overload) add(copy(overload = false))
        if (relay) add(copy(relay = false))
        if (generic) add(copy(generic = false))
        if (spread) add(copy(spread = false))
        for (r in (if (spread) 1 else 0) until rank) add(copy(rank = r))
        for (arg in Argument.entries.take(argument.ordinal)) add(copy(argument = arg))
    }

    companion object {
        fun decode(line: String): Recipe {
            val f = line.split(',')
            require(f.size == 9)
            return Recipe(f[0].toInt(), f[1].toBooleanStrict(), f[2].toBooleanStrict(), f[3].toInt(),
                Argument.valueOf(f[4]), f[5].toBooleanStrict(), f[6].toBooleanStrict(),
                f[7].toBooleanStrict(), f[8].toBooleanStrict())
        }
    }
}

val version = 2
val shapes = buildList {
    val flags = listOf(false, true)
    for (java in flags) for (relay in flags) for (rank in 0..2) for (argument in Argument.entries)
        for (generic in flags) for (spread in flags) if (rank > 0 || !spread)
            add(Recipe(0, java, relay, rank, argument, generic, spread))
}

fun generate(seed: Long, count: Int, shard: Int, shards: Int, nullability: Boolean): List<Recipe> {
    require(count in 1..shapes.size && shards in 1..count && shard in 0 until shards)
    val pool = shapes.toMutableList()
    java.util.Collections.shuffle(pool, Random(seed xor (version.toLong() shl 32)))
    return (shard until count step shards).map { pool[it].copy(ordinal = it, nullability = nullability) }
}

// Each training witness contributes its features once per paired mutation, independent of observation count.
fun select(pool: List<Recipe>, count: Int, witnesses: List<Recipe>): List<Recipe> {
    require(count in 2..pool.size)
    val scores = witnesses.flatMap { it.features() }.groupingBy { it }.eachCount()
    val chosen = pool.take(maxOf(1, count / 4)).toMutableSet()
    val covered = chosen.flatMap { it.features() }.toMutableSet()
    while (chosen.size < count) {
        val best = pool.filterNot { it in chosen }.maxBy { candidate ->
            candidate.features().filterNot { it in covered }.sumOf { 1 + scores.getOrDefault(it, 0) }
        }
        chosen.add(best)
        covered.addAll(best.features())
    }
    return chosen.sortedBy { it.ordinal }
}

fun proposals(batch: List<Recipe>, id: String) = sequence {
    val target = batch.single { it.id == id }
    val others = batch - target
    var width = others.size
    while (width > 0) {
        for (chunk in others.chunked(width)) yield(batch - chunk.toSet())
        width = if (width > 1) (width + 1) / 2 else 0
    }
    for (small in target.simpler()) yield(batch.map { if (it == target) small else it })
}

fun array(element: String, rank: Int) = (0 until rank).fold(element) { type, _ -> "Array<$type>" }

fun Recipe.parent() = buildString {
    appendLine("package generated.$id" + if (java) ";" else "")
    if (java) {
        appendLine("public class Parent<T> {")
        appendLine("    private String trace = \"\";")
        appendLine("    public String getTrace() { return trace; }")
    } else {
        appendLine("open class Parent<T> {")
        appendLine("    var trace = \"\"")
    }
    val depth = rank - if (spread) 1 else 0
    for (decoy in listOf(false, true).take(if (overload) 2 else 1)) {
        val bounded = generic && !decoy
        val tag = when {
            bounded -> "E"
            decoy -> if (java) "int" else "Int"
            else -> "String"
        }
        val trace = if (decoy) "other" else "parent"
        if (java) {
            val bound = if (bounded) "<E extends Comparable<? super E>> " else ""
            val input = "T" + "[]".repeat(depth) + if (spread) "..." else ""
            val output = "T" + "[]".repeat(rank)
            appendLine("    public $bound$output probe($tag tag, $input x) { trace += \"$trace\" + tag; return x; }")
        } else {
            val bound = if (bounded) "<E : Comparable<E>> " else ""
            val input = (if (spread) "vararg " else "") + "x: " + array("T", depth)
            val output = if (spread) "Array<out ${array("T", depth)}>" else array("T", rank)
            appendLine("    fun ${bound}probe(tag: $tag, $input): $output { trace += \"$trace\" + tag; return x }")
        }
    }
    appendLine("}")
}

fun Recipe.child(): String {
    val base = if (relay) "Relay" else "Parent"
    val relaySource = if (relay) "open class Relay<U> : Parent<U>()" else ""
    val nullable = if (nullability) """(if (t.isMarkedNullable) "?" else "") + """ else ""
    val depth = rank + if (argument == Argument.PLAIN) 0 else 1
    val value = (0 until depth).fold("\"value\"") { expr, _ -> "arrayOf($expr)" }
    val receiver = """step("receiver", receiver)"""
    val tag = """step("tag", "$id")"""
    val input = """step("argument", value)"""
    fun invocation(call: String) = """
        val receiver = Child()
        val value: ${array(argument.type, rank)} = $value
        val result: Any? = $call
        listOf(receiver.trace, if (result is Array<*>) result.contentDeepToString() else result as String)
    """.trimIndent()
    val checks = linkedMapOf(
        "input" to "method().parameters.drop(1).map { shape(it.type) }",
        "output" to "shape(method().returnType)",
        "declaration" to "listOf(method().name, shape(method().parameters.first().type))",
        "bounds" to "method().typeParameters.map { p -> listOf(p.name, p.upperBounds.map { shape(it) }) }",
        "vararg" to "method().parameters.last().isVararg",
        "direct" to invocation("$receiver.probe($tag, ${if (spread) "*" else ""}$input)"),
        "invoke" to invocation("method().call($receiver, $tag, $input)"),
    )
    val observations = checks.entries.joinToString("\n") { (op, body) ->
        "    observe(\"$id\", \"$op\") {\n" + body.prependIndent("        ") + "\n    }"
    }
    return """
        package generated.$id

        import harness.*
        import kotlin.reflect.*

        $relaySource
        class Child : $base<${argument.type}>()

        private fun shape(t: KType): String {
            val name = when (val c = t.classifier) {
                is KClass<*> -> c.qualifiedName
                is KTypeParameter -> "#" + c.name
                else -> error("missing classifier")
            }
            return name + ${nullable}t.arguments.joinToString(",", "<", ">") {
                it.variance.toString() + ":" + shape(it.type!!)
            }
        }

        private fun method() = Child::class.members.single {
            it.name == "probe" && it.parameters[1].type.classifier != Int::class
        }

        fun full() {
    """.trimIndent() + "\n$observations\n}\n"
}

fun render(root: File, seed: Long, cases: List<Recipe>) {
    require(cases.isNotEmpty() && cases.zipWithNext().all { (a, b) -> a.ordinal < b.ordinal })
    require(root.mkdirs()) { "Expected fresh fixture directory: $root" }
    __FILE__.parentFile.resolve("fuzz/Trace.kt").copyTo(root.resolve("Trace.kt"))
    val locations = mutableListOf("id\toperation\tfile\tline")
    for (case in cases) {
        val dir = root.resolve(case.id).apply { mkdir() }
        dir.resolve(if (case.java) "Parent.java" else "Parent.kt").writeText(case.parent())
        val file = root.resolve("Full${case.ordinal}.kt")
        val source = case.child()
        file.writeText(source)
        source.lines().forEachIndexed { index, line ->
            if (line.startsWith("    observe(")) locations.add(
                listOf(case.id, line.split('"')[3], file.name, index + 1).joinToString("\t"))
        }
    }
    val calls = cases.joinToString("\n") { "    generated.${it.id}.full()" }
    root.resolve("Full.kt").writeText("package harness\nfun main() {\n$calls\n}\n")
    root.resolve("observations.tsv").writeText(locations.joinToString("\n", postfix = "\n"))
    root.resolve("recipes.csv").writeText("# signatures,$version,$seed\n" +
        "ordinal,java,relay,rank,argument,generic,spread,overload,nullability\n" +
        cases.joinToString("\n", postfix = "\n") { it.encode() })
}

fun selfTest() {
    val batch = generate(942, shapes.size, 0, 1, false)
    check(batch.size == 120 && batch.map { it.copy(ordinal = 0) }.distinct().size == batch.size)
    val sharded = (0..6).flatMap { generate(942, shapes.size, it, 7, false) }.sortedBy { it.ordinal }
    check(batch.map { it.child() to it.parent() } == sharded.map { it.child() to it.parent() })
    check(batch.take(5) == generate(942, 5, 0, 1, false))
    check(runCatching { batch.first().copy(rank = 0, spread = true) }.isFailure)
    check(runCatching { generate(1, 3, 3, 3, false) }.isFailure)
    for (case in batch) {
        check(Recipe.decode(case.encode()) == case)
        for (small in case.simpler()) check(case.id == small.id && small != case && case !in small.simpler())
    }
    for (p in proposals(batch.take(6), "p2")) {
        check(p.single { it.id == "p2" }.ordinal == 2 && p == p.sortedBy { it.ordinal })
    }
    val chosen = select(batch, 8, batch.takeLast(1))
    check(chosen.take(2) == batch.take(2) && chosen.toSet().size == 8)
    check(chosen != select(batch, 8, emptyList()))
    println("Verified ${batch.size} signatures, seven shards, guided selection and reduction")
}

when (args.firstOrNull()) {
    "test" -> selfTest()
    "generate" -> {
        val seed = args[2].toLong()
        val cases = generate(seed, args[3].toInt(), args.getOrNull(4)?.toInt() ?: 0,
            args.getOrNull(5)?.toInt() ?: 1, args.getOrNull(6)?.toBooleanStrict() ?: false)
        render(File(args[1]), seed, cases)
    }
    "guided" -> {
        val seed = args[2].toLong()
        val witnesses = args.drop(4).map { Recipe.decode(it) }
        render(File(args[1]), seed, select(generate(seed, shapes.size, 0, 1, false), args[3].toInt(), witnesses))
    }
    "render" -> render(File(args[1]), args[2].toLong(), args.drop(3).map { Recipe.decode(it) })
    "shrink" -> proposals(args.drop(2).map { Recipe.decode(it) }, args[1]).forEach {
        println(it.joinToString("|") { recipe -> recipe.encode() })
    }
    else -> error("Expected test or generate <directory> <seed> <count> [shard shards nullability]")
}
