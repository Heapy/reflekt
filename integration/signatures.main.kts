#!/usr/bin/env kotlinr

/** Generate a batch with kotlinr integration/signatures.main.kts generate <directory> <seed> <count>. */
import java.io.File
import java.util.Random

enum class Argument(private val template: String, val expression: String) {
    PLAIN("T", "\"value\""),
    ARRAY("Array<T>", "arrayOf(\"value\")"),
    PROJECTED("Array<out T>", "arrayOf(\"value\")"),
    NULLABLE("T?", "null"),
    NULL_ARRAY("Array<T>?", "null"),
    ELEMENTS("Array<T?>", "arrayOf<String?>(null, \"value\")"),
    OUT("Array<out T?>", "arrayOf<String?>(null, \"value\")"),
    IN("Array<in T?>", "arrayOf<Any?>(null, \"value\")"),
    STAR("Array<*>", "arrayOf<Any>(42, \"value\")"),
    NESTED("Array<out Array<T?>?>", "arrayOf(null, arrayOf<String?>(null, \"value\"))");

    fun specialize(type: String) = template.replace("T", type)
    val type get() = specialize("String")
}

enum class Operation { ECHO, CONSUME, EXTENSION, FUNCTION }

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
    val operation: Operation = Operation.ECHO,
    val focus: String = "all",
) {
    val callback get() = operation == Operation.EXTENSION || operation == Operation.FUNCTION
    val invokes get() = focus in listOf("all", "direct", "invoke", "named")

    init {
        require(ordinal >= 0 && rank in 0..2 && (!spread || rank > 0))
        if (operation == Operation.CONSUME) require(java && rank > 0 && !generic)
        if (callback) require(!java && !generic && rank == 0 &&
            argument in listOf(Argument.PLAIN, Argument.NULLABLE))
        require(focus in listOf("all", "input", "output", "bounds", "declaration", "vararg") ||
            invokes || callback && focus == "marker")
    }

    val id get() = "p$ordinal"

    fun encode() = listOf(ordinal, java, relay, rank, argument, generic, spread, overload, nullability, operation, focus)
        .joinToString(",")

    fun features() = listOf("java=$java", "relay=$relay", "rank=$rank", "argument=$argument",
        "generic=$generic", "spread=$spread", "array=$java/$rank/$generic", "substitution=$argument/$relay/$java",
        "operation=$operation", "input=$operation/$argument")

    fun simpler(observation: String) = buildList {
        if (focus == "all") add(copy(focus = observation))
        if (overload) add(copy(overload = false))
        if (relay) add(copy(relay = false))
        if (generic) add(copy(generic = false))
        if (spread) add(copy(spread = false))
        val minimum = if (spread || operation == Operation.CONSUME) 1 else 0
        for (r in minimum until rank) add(copy(rank = r))
        for (arg in Argument.entries.take(argument.ordinal))
            if (!callback || arg == Argument.PLAIN) add(copy(argument = arg))
    }

    companion object {
        fun decode(line: String): Recipe {
            val f = line.split(',')
            require(f.size == 9 || f.size == 11)
            return Recipe(f[0].toInt(), f[1].toBooleanStrict(), f[2].toBooleanStrict(), f[3].toInt(),
                Argument.valueOf(f[4]), f[5].toBooleanStrict(), f[6].toBooleanStrict(),
                f[7].toBooleanStrict(), f[8].toBooleanStrict(), f.getOrNull(9)?.let(Operation::valueOf) ?: Operation.ECHO,
                f.getOrElse(10) { "all" })
        }
    }
}

val version = 3
val flags = listOf(false, true)
val originalArguments = listOf(Argument.PLAIN, Argument.ARRAY, Argument.PROJECTED)
val arrays = buildList {
    for (java in flags) for (relay in flags) for (rank in 0..2) for (argument in originalArguments)
        for (generic in flags) for (spread in flags) if (rank > 0 || !spread)
            add(Recipe(0, java, relay, rank, argument, generic, spread))
}

val substitutions = buildList {
    for (relay in flags) {
        for (argument in Argument.entries - originalArguments) for (java in flags) for (spread in flags)
            add(Recipe(0, java, relay, if (spread) 1 else 0, argument, generic = spread, spread = spread))
        for (argument in listOf(Argument.PLAIN, Argument.PROJECTED, Argument.IN, Argument.STAR))
            for (rank in 1..2) for (spread in flags)
                add(Recipe(0, true, relay, rank, argument, false, spread, operation = Operation.CONSUME))
        for (argument in listOf(Argument.PLAIN, Argument.NULLABLE))
            for (op in listOf(Operation.EXTENSION, Operation.FUNCTION))
                add(Recipe(0, false, relay, 0, argument, false, false, operation = op))
    }
}

fun pool(seed: Long, suite: String): List<Recipe> = when (suite) {
    // Keep the original array permutation so existing seeds still select the same signatures.
    "arrays" -> arrays.shuffled(Random(seed xor (2L shl 32)))
    "substitutions" -> {
        val random = Random(seed xor (version.toLong() shl 32))
        val groups = substitutions.groupBy { it.operation }.values.map { it.shuffled(random) }
        (0 until groups.maxOf { it.size }).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }
    }
    else -> error("Unknown suite $suite")
}

fun generate(pool: List<Recipe>, count: Int, shard: Int = 0, shards: Int = 1, nullability: Boolean = false): List<Recipe> {
    require(count in 1..pool.size && shards in 1..count && shard in 0 until shards)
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

fun proposals(batch: List<Recipe>, id: String, observation: String) = sequence {
    val target = batch.single { it.id == id }
    val others = batch - target
    var width = others.size
    while (width > 0) {
        for (chunk in others.chunked(width)) yield(batch - chunk.toSet())
        width = if (width > 1) (width + 1) / 2 else 0
    }
    for (small in target.simpler(observation)) yield(batch.map { if (it == target) small else it })
}

fun array(element: String, rank: Int) = (0 until rank).fold(element) { type, _ -> "Array<$type>" }

fun Recipe.parent() = buildString {
    appendLine("package generated.$id" + if (java) ";" else "")
    if (java) {
        appendLine("public class Parent<T> {")
        if (invokes) {
            appendLine("    private String trace = \"\";")
            appendLine("    public String getTrace() { return trace; }")
        }
    } else {
        appendLine("open class Parent<T> {")
        if (invokes) appendLine("    var trace = \"\"")
    }
    val depth = rank - if (spread) 1 else 0
    for (decoy in listOf(false, true).take(if (overload) 2 else 1)) {
        val bounded = generic && !decoy
        val tag = when {
            bounded -> "E"
            decoy -> if (java) "int" else "Int"
            callback -> "T"
            else -> "String"
        }
        val trace = if (decoy) "other" else "parent"
        val effect = if (invokes) "trace += \"$trace\" + tag; " else ""
        if (java) {
            val bound = if (bounded) "<E extends Comparable<? super E>> " else ""
            val input = "T" + "[]".repeat(depth) + if (spread) "..." else ""
            val consume = operation == Operation.CONSUME
            val output = if (consume) "String" else "T" + "[]".repeat(rank)
            val body = if (consume) "java.util.Arrays.deepToString(x)" else "x"
            appendLine("    public $bound$output probe($tag tag, $input x) { ${effect}return $body; }")
        } else if (callback) {
            val input = if (operation == Operation.EXTENSION) "T.() -> String" else "(T) -> String"
            val body = if (decoy) "\"other\"" else "x(tag)"
            appendLine("    fun probe(tag: $tag, x: $input): String { ${effect}return $body }")
        } else {
            val bound = if (bounded) "<E : Comparable<E>> " else ""
            val input = (if (spread) "vararg " else "") + "x: " + array("T", depth)
            val output = if (spread) "Array<out ${array("T", depth)}>" else array("T", rank)
            appendLine("    fun ${bound}probe(tag: $tag, $input): $output { ${effect}return x }")
        }
    }
    appendLine("}")
}

fun Recipe.shapeHelper(): String {
    if (focus !in listOf("all", "input", "output", "bounds", "declaration")) return ""
    val nullable = if (nullability) """(if (t.isMarkedNullable) "?" else "") + """ else ""
    return """
        private fun shape(t: KType): String {
            val name = when (val c = t.classifier) {
                is KClass<*> -> c.qualifiedName
                is KTypeParameter -> "#" + c.name
                else -> error("missing classifier")
            }
            return name + ${nullable}t.arguments.joinToString(",", "<", ">") { projection ->
                projection.type?.let { projection.variance.toString() + ":" + shape(it) } ?: "*"
            }
        }

    """.trimIndent() + "\n"
}

fun Recipe.child(): String {
    val base = if (relay) "Relay<String>" else "Parent<${argument.type}>"
    val relaySource = if (relay) "open class Relay<U> : Parent<${argument.specialize("U")}>()" else ""
    val value = when (operation) {
        Operation.EXTENSION -> """${argument.type}.() -> String = { step("body", this + "!") }"""
        Operation.FUNCTION -> """(${argument.type}) -> String = { step("body", it + "!") }"""
        else -> {
            val expr = (0 until rank).fold(argument.expression) { acc, i ->
                "arrayOf<${array(argument.type, i)}>($acc)"
            }
            "${array(argument.type, rank)} = $expr"
        }
    }
    val receiver = """step("receiver", receiver)"""
    val tag = """step("tag", "$id")"""
    val input = """step("argument", value)"""
    fun invocation(call: String) = """
        val receiver = Child()
        val value: $value
        val result: Any? = $call
        listOf(receiver.trace, if (result is Array<*>) result.contentDeepToString() else result as String?)
    """.trimIndent()
    val checks = linkedMapOf(
        "input" to "method().parameters.drop(1).map { shape(it.type) }",
        "output" to "shape(method().returnType)",
        "declaration" to "listOf(method().name, shape(method().parameters.first().type))",
        "bounds" to "method().typeParameters.map { p -> listOf(p.name, p.upperBounds.map { shape(it) }) }",
        "vararg" to "method().parameters.last().isVararg",
        "direct" to invocation("$receiver.probe($tag, ${if (spread) "*" else ""}$input)"),
        "invoke" to invocation("method().call($receiver, $tag, $input)"),
        "named" to invocation("""method().let { fn ->
            val values = listOf<Any?>($receiver, $tag, $input)
            fn.callBy(fn.parameters.zip(values).reversed().toMap())
        }"""),
    )
    if (callback) checks["marker"] = "method().parameters.last().type.hasAnnotation<ExtensionFunctionType>()"
    if (focus != "all") {
        val required = when (focus) {
            "direct", "invoke" -> setOf("direct", "invoke")
            "named" -> setOf("direct", "named")
            else -> setOf(focus)
        }
        checks.keys.retainAll(required)
    }
    val observations = checks.entries.joinToString("\n") { (op, body) ->
        "    observe(\"$id\", \"$op\") {\n" + body.prependIndent("        ") + "\n    }"
    }
    return """
        package generated.$id

        import harness.*
        import kotlin.reflect.*
        ${if ("marker" in checks) "import kotlin.reflect.full.hasAnnotation" else ""}

        $relaySource
        class Child : $base()
    """.trimIndent() + "\n\n" + shapeHelper() + """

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
        "ordinal,java,relay,rank,argument,generic,spread,overload,nullability,operation,focus\n" +
        cases.joinToString("\n", postfix = "\n") { it.encode() })
}

fun selfTest(suite: String, size: Int) {
    val pool = pool(942, suite)
    check(pool.size == size)
    val batch = generate(pool, size)
    check(batch.size == size && batch.map { it.copy(ordinal = 0) }.distinct().size == batch.size)
    val sharded = (0..6).flatMap { generate(pool(942, suite), size, it, 7) }.sortedBy { it.ordinal }
    check(batch.map { it.child() to it.parent() } == sharded.map { it.child() to it.parent() })
    check(batch.take(5) == generate(pool(942, suite), 5))
    check(runCatching { batch.first().copy(rank = 0, spread = true) }.isFailure)
    check(runCatching { generate(batch, 3, 3, 3) }.isFailure)
    for (case in batch) {
        check(Recipe.decode(case.encode()) == case)
        val source = case.child()
        check(source.lines().count { "observe(" in it } == if (case.callback) 9 else 8)
        check(("hasAnnotation<ExtensionFunctionType>" in source) == case.callback)
        for (small in case.simpler("input")) {
            check(case.id == small.id && small != case && case !in small.simpler("input"))
            check(Recipe.decode(small.encode()) == small)
        }
        val focused = case.copy(focus = "input")
        check(focused.child().lines().count { "observe(" in it } == 1 && "trace" !in focused.parent())
        val named = case.copy(focus = "named").child()
        check(".callBy(" in named && ".probe(" in named && ".call(" !in named)
    }
    for (p in proposals(batch.take(6), "p2", "input")) {
        check(p.single { it.id == "p2" }.ordinal == 2 && p == p.sortedBy { it.ordinal })
    }
    val chosen = select(batch, 8, batch.takeLast(1))
    check(chosen.take(2) == batch.take(2) && chosen.toSet().size == 8)
    check(chosen != select(batch, 8, emptyList()))
    println("Verified ${batch.size} signatures in $suite, seven shards, guided selection and reduction")
}

when (args.firstOrNull()) {
    "test" -> {
        selfTest("arrays", 120)
        selfTest("substitutions", 96)
    }
    "generate" -> {
        val seed = args[2].toLong()
        val cases = generate(pool(seed, args.getOrElse(7) { "arrays" }), args[3].toInt(), args.getOrNull(4)?.toInt() ?: 0,
            args.getOrNull(5)?.toInt() ?: 1, args.getOrNull(6)?.toBooleanStrict() ?: false)
        render(File(args[1]), seed, cases)
    }
    "guided" -> {
        val seed = args[2].toLong()
        val pool = pool(seed, args[4])
        val witnesses = args.drop(6).map { Recipe.decode(it) }
        val candidates = generate(pool, pool.size, nullability = args[5].toBooleanStrict())
        render(File(args[1]), seed, select(candidates, args[3].toInt(), witnesses))
    }
    "render" -> render(File(args[1]), args[2].toLong(), args.drop(3).map { Recipe.decode(it) })
    "shrink" -> proposals(args.drop(3).map { Recipe.decode(it) }, args[1], args[2]).forEach {
        println(it.joinToString("|") { recipe -> recipe.encode() })
    }
    else -> error("Expected test or generate <directory> <seed> <count> [shard shards nullability suite]")
}
