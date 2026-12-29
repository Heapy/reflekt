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

enum class Operation { ECHO, CONSUME, EXTENSION, FUNCTION, DECLARED_NULLABLE }
enum class Relay { NONE, KOTLIN, JAVA, JAVA_STRING }

data class Recipe(
    val ordinal: Int,
    val java: Boolean,
    val relay: Relay,
    val rank: Int,
    val argument: Argument,
    val generic: Boolean,
    val spread: Boolean,
    val overload: Boolean = true,
    val nullability: Boolean = false,
    val operation: Operation = Operation.ECHO,
    val focus: String = "all",
    val arity: Int = 2,
) {
    val callback get() = operation == Operation.EXTENSION || operation == Operation.FUNCTION
    val javaRelay get() = relay == Relay.JAVA || relay == Relay.JAVA_STRING
    val declaredNullable get() = operation == Operation.DECLARED_NULLABLE
    val invokes get() = focus in listOf("all", "direct", "invoke", "named", "omitted", "missingRequired")
    val defaultSlots get() = listOf(2, 30, 31, 32).filter { it < arity }

    init {
        require(ordinal >= 0 && rank in 0..2 && (!spread || rank > 0))
        if (javaRelay) require(!java && (operation == Operation.ECHO || declaredNullable) && arity == 2)
        if (declaredNullable || relay == Relay.JAVA_STRING) require(!java && argument == Argument.PLAIN)
        if (operation == Operation.CONSUME) require(java && rank > 0 && !generic)
        if (callback) require(!java && !generic && rank == 0 &&
            argument in listOf(Argument.PLAIN, Argument.NULLABLE))
        if (arity != 2) require(arity in 31..33 && !java && !generic && operation == Operation.ECHO && rank == 0)
        if (focus in maskChecks) require(arity > 2)
        require(focus in listOf("all", "input", "output", "bounds", "declaration", "vararg") ||
            invokes || callback && focus == "marker" || focus == "optional")
    }

    val id get() = "p$ordinal"

    fun encode() = listOf(ordinal, java, relay, rank, argument, generic, spread, overload, nullability, operation, focus, arity)
        .joinToString(",")

    fun features() = listOf("java=$java", "relay=$relay", "rank=$rank", "argument=$argument",
        "generic=$generic", "spread=$spread", "array=$java/$rank/$generic", "substitution=$argument/$relay/$java",
        "operation=$operation", "input=$operation/$argument", "arity=$arity")

    fun simpler(observation: String) = buildList {
        if (focus == "all") {
            val focused = copy(focus = observation)
            // Every parameter shape is part of an exact input witness. Preserve them on the first attempt.
            if (observation == "input") add(focused.copy(overload = false))
            val minimal = focused.copy(overload = false, relay = Relay.NONE, spread = false, argument = Argument.PLAIN,
                generic = generic && observation == "bounds", rank = if (operation == Operation.CONSUME) 1 else 0,
                arity = if (observation in maskChecks) 31 else 2)
            add(minimal)
            if (relay != Relay.NONE) add(minimal.copy(relay = relay))
            add(focused)
        }
        if (overload) add(copy(overload = false))
        if (relay != Relay.NONE) add(copy(relay = Relay.NONE))
        if (declaredNullable) add(copy(operation = Operation.ECHO))
        if (generic) add(copy(generic = false))
        if (spread) add(copy(spread = false))
        if (arity > 2) {
            if (observation !in maskChecks) add(copy(arity = 2))
            for (width in 31 until arity) add(copy(arity = width))
        }
        val minimum = if (spread || operation == Operation.CONSUME) 1 else 0
        for (r in minimum until rank) add(copy(rank = r))
        for (arg in Argument.entries.take(argument.ordinal))
            if (!callback || arg == Argument.PLAIN) add(copy(argument = arg))
    }.distinct()

    companion object {
        val maskChecks = setOf("optional", "omitted", "missingRequired")

        fun decode(line: String): Recipe {
            val f = line.split(',')
            require(f.size == 9 || f.size == 11 || f.size == 12)
            val relay = when (f[2]) {
                "false" -> Relay.NONE
                "true" -> Relay.KOTLIN
                else -> Relay.valueOf(f[2])
            }
            return Recipe(f[0].toInt(), f[1].toBooleanStrict(), relay, f[3].toInt(),
                Argument.valueOf(f[4]), f[5].toBooleanStrict(), f[6].toBooleanStrict(),
                f[7].toBooleanStrict(), f[8].toBooleanStrict(), f.getOrNull(9)?.let(Operation::valueOf) ?: Operation.ECHO,
                f.getOrElse(10) { "all" }, f.getOrNull(11)?.toInt() ?: 2)
        }
    }
}

val version = 6
val flags = listOf(false, true)
val kotlinPaths = listOf(Relay.NONE, Relay.KOTLIN)
val originalArguments = listOf(Argument.PLAIN, Argument.ARRAY, Argument.PROJECTED)
val arrays = buildList {
    for (java in flags) for (relay in kotlinPaths) for (rank in 0..2) for (argument in originalArguments)
        for (generic in flags) for (spread in flags) if (rank > 0 || !spread)
            add(Recipe(0, java, relay, rank, argument, generic, spread))
}

val substitutions = buildList {
    for (relay in kotlinPaths) {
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

val defaults = buildList {
    for (width in 31..33) for (relay in kotlinPaths)
        for (argument in listOf(Argument.PLAIN, Argument.NULLABLE, Argument.OUT, Argument.STAR))
            add(Recipe(0, false, relay, 0, argument, false, false, arity = width))
}

val relays = buildList {
    for (argument in listOf(Argument.PLAIN, Argument.NULLABLE, Argument.ELEMENTS, Argument.OUT, Argument.IN))
        for (rank in 0..2) for (generic in flags) for (spread in flags) if (rank > 0 || !spread)
            add(Recipe(0, false, Relay.JAVA, rank, argument, generic, spread))
}

// Hold the argument and signature fixed while varying where the question mark and substitution originate.
fun declarations(seed: Long): List<Recipe> {
    val forms = arrays.filter { !it.java && it.relay == Relay.NONE && it.argument == Argument.PLAIN }
    val ordered = forms.take(1) + forms.drop(1).shuffled(Random(seed xor (6L shl 32)))
    return ordered.flatMap { plain ->
        val nullable = plain.copy(operation = Operation.DECLARED_NULLABLE)
        listOf(nullable, nullable.copy(relay = Relay.JAVA), nullable.copy(relay = Relay.JAVA_STRING),
            plain.copy(relay = Relay.JAVA_STRING))
    }
}

fun interleave(groups: Collection<List<Recipe>>) =
    (0 until groups.maxOf { it.size }).flatMap { i -> groups.mapNotNull { it.getOrNull(i) } }

fun balanced(groups: Collection<List<Recipe>>, random: Random) = interleave(groups.map { it.shuffled(random) })

val families = linkedMapOf("arrays" to 120, "substitutions" to 96, "defaults" to 24, "relays" to 50)

// Keep each suite's original permutation so existing seeds still select the same signatures.
fun pool(seed: Long, suite: String): List<Recipe> = when (suite) {
    "arrays" -> arrays.shuffled(Random(seed xor (2L shl 32)))
    "substitutions" -> balanced(substitutions.groupBy { it.operation }.values, Random(seed xor (3L shl 32)))
    "defaults" -> balanced(defaults.groupBy { it.arity }.values, Random(seed xor (4L shl 32)))
    "relays" -> balanced(relays.groupBy { it.argument }.values, Random(seed xor (5L shl 32)))
    "declarations" -> declarations(seed)
    "mixed" -> interleave(families.keys.map { pool(seed, it) })
    else -> error("Unknown suite $suite")
}

fun generate(pool: List<Recipe>, count: Int, shard: Int = 0, shards: Int = 1, nullability: Boolean = true): List<Recipe> {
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

// JVM masks number value parameters from zero. The reflected dispatch receiver takes slot zero separately.
fun Recipe.extraArguments(render: (Int) -> String) = (2 until arity).joinToString("") { ", " + render(it) }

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
        val suffix = if (arity == 2) "" else " + listOf(" + (2 until arity).joinToString { "a$it" } + ")"
        val effect = if (invokes) "trace += \"$trace\" + tag$suffix; " else ""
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
            val item = if (declaredNullable) "T?" else "T"
            val input = (if (spread) "vararg " else "") + "x: " + array(item, depth)
            val output = if (spread) "Array<out ${array(item, depth)}>" else array(item, rank)
            val extras = extraArguments { i ->
                "a$i: Int" + if (!decoy && i in defaultSlots) " = ${100 + i}" else ""
            }
            appendLine("    fun ${bound}probe(tag: $tag, $input$extras): $output { ${effect}return x }")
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

fun Recipe.relaySource(): String {
    val signature = when (relay) {
        Relay.JAVA -> "Relay<U> extends Parent<U>"
        Relay.JAVA_STRING -> "Relay extends Parent<String>"
        else -> error("Expected a Java intermediate class")
    }
    return "package generated.$id;\npublic class $signature {}\n"
}

fun Recipe.child(): String {
    val base = when (relay) {
        Relay.NONE -> "Parent<${argument.type}>"
        Relay.KOTLIN -> "Relay<String>"
        Relay.JAVA -> "Relay<${argument.type}>"
        Relay.JAVA_STRING -> "Relay"
    }
    val value = when (operation) {
        Operation.EXTENSION -> """${argument.type}.() -> String = { step("body", this + "!") }"""
        Operation.FUNCTION -> """(${argument.type}) -> String = { step("body", it + "!") }"""
        else -> {
            val valueArgument = if (declaredNullable) Argument.NULLABLE else argument
            val expr = (0 until rank).fold(valueArgument.expression) { acc, i ->
                "arrayOf<${array(valueArgument.type, i)}>($acc)"
            }
            "${array(valueArgument.type, rank)} = $expr"
        }
    }
    val receiver = """step("receiver", receiver)"""
    val tag = """step("tag", "$id")"""
    val input = """step("argument", value)"""
    val extras = extraArguments { i -> (if (i in defaultSlots) 100 + i else i).toString() }
    fun callBy(skip: List<Int> = emptyList()): String {
        val filter = if (skip.isEmpty()) "" else ".filterIndexed { i, _ -> i !in setOf(${skip.joinToString()}) }"
        return """method().let { fn ->
            val values = listOf<Any?>($receiver, $tag, $input$extras)
            fn.callBy(fn.parameters.zip(values)$filter.reversed().toMap())
        }"""
    }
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
        "direct" to invocation("$receiver.probe($tag, ${if (spread) "*" else ""}$input$extras)"),
        "invoke" to invocation("method().call($receiver, $tag, $input$extras)"),
        "named" to invocation(callBy()),
    )
    if (arity > 2) {
        checks["optional"] = "method().parameters.filter { it.isOptional }.map { it.index }"
        checks["omitted"] = invocation(callBy(defaultSlots.map { it + 1 }))
        checks["missingRequired"] = invocation(
            """try { ${callBy(listOf(1))}; "accepted" } catch (_: IllegalArgumentException) { "rejected" }""")
    }
    if (callback) checks["marker"] = "method().parameters.last().type.hasAnnotation<ExtensionFunctionType>()"
    if (focus != "all") {
        val required = when (focus) {
            "direct", "invoke" -> setOf("direct", "invoke")
            "named", "omitted" -> setOf("direct", focus)
            "missingRequired" -> setOf("direct", "named", focus)
            else -> setOf(focus)
        }
        checks.keys.retainAll(required)
    }
    val observations = checks.entries.joinToString("\n") { (op, body) ->
        "    observe(\"$id\", \"$op\") {\n" + body.prependIndent("        ") + "\n    }"
    }
    return buildString {
        appendLine("package generated.$id")
        appendLine()
        appendLine("import harness.*")
        appendLine("import kotlin.reflect.*")
        if ("marker" in checks) appendLine("import kotlin.reflect.full.hasAnnotation")
        appendLine()
        if (relay == Relay.KOTLIN) appendLine("open class Relay<U> : Parent<${argument.specialize("U")}>()")
        appendLine("class Child : $base()")
        appendLine()
        append(shapeHelper())
        appendLine("""
            private fun method() = Child::class.members.single {
                it.name == "probe" && it.parameters[1].type.classifier != Int::class
            }

            fun full() {
        """.trimIndent())
        appendLine(observations)
        appendLine("}")
    }
}

fun render(root: File, seed: Long, cases: List<Recipe>, suite: String = "reduced") {
    require(cases.isNotEmpty() && cases.zipWithNext().all { (a, b) -> a.ordinal < b.ordinal })
    require(root.mkdirs()) { "Expected fresh fixture directory: $root" }
    __FILE__.parentFile.resolve("fuzz/Trace.kt").copyTo(root.resolve("Trace.kt"))
    val locations = mutableListOf("id\toperation\tfile\tline")
    for (case in cases) {
        val dir = root.resolve(case.id).apply { mkdir() }
        dir.resolve(if (case.java) "Parent.java" else "Parent.kt").writeText(case.parent())
        if (case.javaRelay) dir.resolve("Relay.java").writeText(case.relaySource())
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
    root.resolve("recipes.csv").writeText("# signatures,$version,$seed,$suite\n" +
        "ordinal,java,relay,rank,argument,generic,spread,overload,nullability,operation,focus,arity\n" +
        cases.joinToString("\n", postfix = "\n") { it.encode() })
}

fun selfTest(suite: String, size: Int) {
    val all = pool(942, suite)
    check(all.size == size)
    val batch = generate(all, size)
    check(batch.size == size && batch.map { it.copy(ordinal = 0) }.distinct().size == batch.size)
    check(batch.all { it.nullability })
    check(generate(all, 1, nullability = false).single() == batch.first().copy(nullability = false))
    val sharded = (0..6).flatMap { generate(pool(942, suite), size, it, 7) }.sortedBy { it.ordinal }
    fun sources(recipe: Recipe) = listOfNotNull(recipe.child(), recipe.parent(),
        if (recipe.javaRelay) recipe.relaySource() else null)
    check(batch.map(::sources) == sharded.map(::sources))
    check(batch.take(5) == generate(pool(942, suite), 5))
    check(runCatching { batch.first().copy(rank = 0, spread = true) }.isFailure)
    check(runCatching { generate(batch, 3, 3, 3) }.isFailure)
    for (case in batch) {
        check(Recipe.decode(case.encode()) == case)
        val source = case.child()
        if (case.javaRelay) {
            val specialization = if (case.relay == Relay.JAVA) "<${case.argument.type}>" else ""
            check("class Child : Relay$specialization()" in source && "class Relay" !in source)
            check(runCatching { case.copy(java = true) }.isFailure)
            check(case.simpler("input").any { it.relay == Relay.NONE })
        }
        if (case.declaredNullable) {
            check("T?" in case.parent() && "null" in source)
            check(runCatching { case.copy(argument = Argument.NULLABLE) }.isFailure)
        }
        val count = when {
            case.callback -> 9
            case.arity > 2 -> 8 + Recipe.maskChecks.size
            else -> 8
        }
        check(source.lines().count { "observe(" in it } == count)
        check(("hasAnnotation<ExtensionFunctionType>" in source) == case.callback)
        for (small in case.simpler("input")) {
            check(case.id == small.id && small != case && case !in small.simpler("input"))
            check(Recipe.decode(small.encode()) == small)
        }
        val focused = case.copy(focus = "input")
        check(case.simpler("input").first() == focused.copy(overload = false))
        check(focused.child().lines().count { "observe(" in it } == 1 && "trace" !in focused.parent())
        val named = case.copy(focus = "named").child()
        check(".callBy(" in named && ".probe(" in named && ".call(" !in named)
        if (case.arity > 2) {
            val omitted = case.copy(focus = "omitted")
            val indices = when (case.arity) {
                31 -> "3, 31"
                32 -> "3, 31, 32"
                else -> "3, 31, 32, 33"
            }
            check("i !in setOf($indices)" in omitted.child())
            check(omitted.simpler("omitted").all { it.arity > 2 })
            check(runCatching { omitted.copy(java = true) }.isFailure)
        }
    }
    for (p in proposals(batch.take(6), "p2", "input")) {
        check(p.single { it.id == "p2" }.ordinal == 2 && p == p.sortedBy { it.ordinal })
    }
    val chosen = select(batch, 8, batch.takeLast(1))
    check(chosen.take(2) == batch.take(2) && chosen.toSet().size == 8)
    if (suite == "defaults") check(batch.take(3).map { it.arity } == listOf(31, 32, 33))
    if (suite == "declarations") {
        check(batch.first().rank == 0 && !batch.first().generic)
        for ((direct, generic, fixed, plain) in all.chunked(4)) {
            check(direct.copy(relay = Relay.JAVA) == generic)
            check(direct.copy(relay = Relay.JAVA_STRING) == fixed)
            check(fixed.copy(operation = Operation.ECHO) == plain)
        }
    }
    val diverse = select(batch, 8, emptyList())
    check(batch.any { select(batch, 8, listOf(it)) != diverse })
    println("Verified ${batch.size} signatures in $suite, seven shards, guided selection and reduction")
}

when (args.firstOrNull()) {
    "test" -> {
        check(Recipe.decode("0,true,true,1,PLAIN,false,false,false,true").relay == Relay.KOTLIN)
        check(Recipe.decode("0,true,false,1,PLAIN,false,false,false,true,ECHO,input,2").relay == Relay.NONE)
        families.forEach { (name, size) -> selfTest(name, size) }
        selfTest("declarations", 40)
        val mixed = pool(942, "mixed")
        check(mixed.take(families.size) == families.keys.map { pool(942, it).first() })
        selfTest("mixed", families.values.sum())
    }
    "generate" -> {
        val seed = args[2].toLong()
        val suite = args.getOrElse(7) { "arrays" }
        val cases = generate(pool(seed, suite), args[3].toInt(), args.getOrNull(4)?.toInt() ?: 0,
            args.getOrNull(5)?.toInt() ?: 1, args.getOrNull(6)?.toBooleanStrict() ?: true)
        render(File(args[1]), seed, cases, suite)
    }
    "guided" -> {
        val seed = args[2].toLong()
        val pool = pool(seed, args[4])
        val witnesses = args.drop(6).map { Recipe.decode(it) }
        val candidates = generate(pool, pool.size, nullability = args[5].toBooleanStrict())
        render(File(args[1]), seed, select(candidates, args[3].toInt(), witnesses), args[4])
    }
    "render" -> render(File(args[1]), args[2].toLong(), args.drop(3).map { Recipe.decode(it) })
    "shrink" -> proposals(args.drop(3).map { Recipe.decode(it) }, args[1], args[2]).forEach {
        println(it.joinToString("|") { recipe -> recipe.encode() })
    }
    else -> error("Expected test or generate <directory> <seed> <count> [shard shards nullability suite]")
}
