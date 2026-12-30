package io.heapy.reflekt.invocation

/** The child knows the value representation. The installed parent owns the call and its defaults. */
internal class ValueArgument(val unboxesNullable: Boolean, val zero: () -> Any)

internal class ValueArgumentBody(
    private val target: (Arguments) -> Any?,
    private val slots: List<IndexedValue<ValueArgument>>,
) : (Arguments) -> Any? {
    override fun invoke(args: Arguments): Any? {
        var adapted: Array<Any?>? = null
        for (i in slots.indices) {
            val (index, argument) = slots[i]
            if ((adapted ?: args)[index] != null) continue
            // A Java caller can pass a covariant, borrowed array. Snapshot it before
            // initializing a wrapper, which can run arbitrary class initialization code.
            if (adapted == null) adapted = args.copyInto(arrayOfNulls<Any?>(args.size))
            adapted[index] = argument.zero()
        }
        return target(adapted ?: args)
    }
}
