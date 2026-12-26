package io.heapy.reflekt.invocation

import kotlin.reflect.KFunction
import kotlin.reflect.KParameter

private data class BoundParameter(val original: KParameter) : KParameter by original {
    override val index get() = original.index - 1
}

/** A receiver belongs to this view only. It never becomes part of a declaration or cache key. */
internal class BoundFunction(
    override val declaration: GeneratedFunction, override val receiver: Any?,
) : IndexedInvoker, KFunction<Any?> by declaration {
    override val parameters: List<KParameter> = buildList {
        for (i in 1 until declaration.parameters.size) add(BoundParameter(declaration.parameters[i]))
    }

    override fun call(vararg args: Any?) = dispatch(args)
    override fun callBy(args: Map<KParameter, Any?>) = dispatchBy(args, parameters)
}
