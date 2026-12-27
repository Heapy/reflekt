"""JVM metadata generation must handle large methods and annotation payloads accepted by ordinary Kotlin."""
from pathlib import Path
import sys

project = Path(sys.argv[1])
module = project / "width"
src = module / "src/main/kotlin"
src.mkdir(parents=True, exist_ok=True)
with (project / "settings.gradle.kts").open("a") as settings:
    settings.write('\ninclude("width")\n')
(module / "build.gradle.kts").write_text("""
plugins {
    kotlin("jvm")
    id("io.heapy.reflekt")
    application
}

application { mainClass = "checks.MainKt" }
reflekt { dsl.set(true); indexIncludes.set(setOf("fixtures.*")) }
""")


def parameters(size, prefix="", type_name="Int"):
    return ", ".join(f"{prefix}p{i}: {type_name}" for i in range(size))


# Either section fits alone. Generic constructors and members share one JVM initializer.
with (src / "Joint.kt").open("w") as out:
    out.write("package fixtures\nclass Joint<T> {\n")
    for i in range(11):
        out.write(f"    constructor({parameters(75 + i)})\n")
        out.write(f"    fun f{i}({parameters(75 + i)}) = p0\n")
    out.write("}\n")

# A group of nested signatures, followed by one that needs splitting inside a single projection array.
with (src / "Nested.kt").open("w") as out:
    out.write("package fixtures\nclass Nested<T> {\n")
    for i in range(48):
        out.write(f"    fun nested{i}({parameters(19, type_name='List<Map<String, List<T>>>')}) = p0\n")
    deep = "List<" * 15 + "T" + ">" * 15
    out.write(f"    fun deep({parameters(185, type_name=deep)}) = p0\n}}\n")

# No per-row limit can split one exceptionally large declaration.
markers = [f"Flag{i}" for i in range(128)]
(src / "Markers.kt").write_text(
    "package markers\n@Repeatable annotation class Many\n"
    "annotation class Payload(val codes: IntArray, val words: Array<String>)\n"
    + "".join(f"annotation class {name}\n" for name in markers)
)
flags = "".join(f"@{name} " for name in markers)
(src / "Wide.kt").write_text(
    "package fixtures\nimport markers.*\n"
    f"class Wide {{ fun apply({parameters(108, flags)}) = p0 + p107 }}\n"
    f"class Routes {{ {'@Many ' * 7000}fun repeated() = Unit }}\n"
)
codes = ",".join(str(i % 7 + 1) for i in range(14000))
words = ",".join(f'"s{i % 17}"' for i in range(1025))
segments = "".join(f"@Segment({i}, [{','.join(['1'] * 64)}]) " for i in range(220))
fields = ", ".join(f"val a{i}: IntArray" for i in range(15))
arguments = ", ".join(f"[{','.join([str(i)] * 990)}]" for i in range(15))
(src / "Arrays.kt").write_text(
    "package fixtures\nimport markers.*\n"
    "@Repeatable annotation class Segment(val ordinal: Int, val codes: IntArray)\n"
    f"annotation class Rich({fields})\n"
    f"class Arrays {{ @Rich({arguments}) fun rich() = Unit\n"
    f"    @Payload([{codes}], [{words}]) fun annotated() = Unit\n"
    f"    {segments}fun segmented() = Unit }}\n"
)

(src / "Main.kt").write_text("""
package checks

import fixtures.*
import markers.*
import io.heapy.reflekt.Reflekt
import io.heapy.reflekt.runtime.indexedValueParameters
import io.heapy.reflekt.runtime.indexedAnnotations

fun main() {
    val methods = Reflekt.methods().declaredIn(Joint::class).toList()
    check(methods.map { indexedValueParameters(it).size }.sorted() == (75..85).toList())
    val constructors = Joint::class.constructors
    check(constructors.map { it.parameters.size }.sorted() == (75..85).toList())
    val instance = constructors.single { it.parameters.size == 75 }.call(*Array(75) { it })
    check(methods.single { it.name == "f10" }.call(instance, *Array(85) { it + 17 }) == 17)

    val nested = Reflekt.methods().declaredIn(Nested::class).toList()
    check(nested.size == 49)
    val deep = nested.single { it.name == "deep" }
    val slots = indexedValueParameters(deep)
    check(slots.size == 185)
    for (slot in slots) {
        var type = slot.type
        repeat(15) {
            check(type.classifier == List::class)
            type = requireNotNull(type.arguments.single().type)
        }
        check((type.classifier as kotlin.reflect.KTypeParameter).name == "T")
    }
    check(nested.filter { it != deep }.all { indexedValueParameters(it).size == 19 })
    var example: Any = 0
    repeat(15) { example = listOf(example) }
    check(deep.call(Nested<Int>(), *Array(185) { example }) === example)

    val wide = Reflekt.methods().declaredIn(Wide::class).toList().single()
    val params = indexedValueParameters(wide)
    check(params.size == 108)
    for ((i, parameter) in params.withIndex()) {
        check(parameter.name == "p$i" && parameter.index == i + 1)
        check(parameter.annotations.map { it.annotationClass.simpleName } == (0 until 128).map { "Flag$it" })
    }
    check(wide.call(Wide(), *Array(108) { it + 1 }) == 109)

    val repeated = Reflekt.methods().declaredIn(Routes::class).withAnnotation<Many>().toList().single()
    val markers = indexedAnnotations(repeated)
    check(markers.size == 7000 && markers.all { it is Many })

    val carrier = Reflekt.methods().declaredIn(Arrays::class).withAnnotation<Payload>().toList().single()
    val payload = indexedAnnotations(carrier).single() as Payload
    check(payload.codes.contentEquals(IntArray(14000) { it % 7 + 1 }))
    check(payload.words.contentEquals(Array(1025) { "s${it % 17}" }))
    val segmented = Reflekt.methods().declaredIn(Arrays::class).withAnnotation<Segment>().toList().single()
    val segments = indexedAnnotations(segmented)
    check(segments.size == 220)
    for ((i, segment) in segments.withIndex()) {
        check(segment is Segment && segment.ordinal == i && segment.codes.contentEquals(IntArray(64) { 1 }))
    }
    val richMethod = Reflekt.methods().declaredIn(Arrays::class).withAnnotation<Rich>().toList().single()
    val rich = indexedAnnotations(richMethod).single() as Rich
    val arrays = with(rich) { listOf(a0, a1, a2, a3, a4, a5, a6, a7, a8, a9, a10, a11, a12, a13, a14) }
    for ((i, array) in arrays.withIndex()) check(array.contentEquals(IntArray(990) { i }))
    println("Large metadata OK")
}
""")
