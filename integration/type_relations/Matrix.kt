package relations

import kotlin.reflect.KType
import kotlin.reflect.typeOf

// Compiled without the plugin. The index cannot infer this argument from the erased class.
private class Foreign : Comparable<Number> {
    override fun compareTo(other: Number): Int = 0
}

fun matrix(args: Array<String>, relation: (KType, KType) -> Boolean?) {
    if (args.singleOrNull() == "foreign") {
        println(relation(typeOf<Foreign>(), typeOf<Comparable<Number>>()))
        return
    }
    val types = tokens()
    for ((i, source) in types.withIndex()) {
        val row = StringBuilder()
        for ((j, target) in types.withIndex()) {
            try {
                row.append(if (checkNotNull(relation(source, target))) '1' else '0')
            } catch (failure: Exception) {
                throw AssertionError("Pair $i/$j ($source <: $target)", failure)
            }
        }
        println("$i $row")
    }
}
