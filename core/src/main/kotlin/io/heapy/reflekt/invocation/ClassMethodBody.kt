package io.heapy.reflekt.invocation

/** A projected interface can own the Kotlin signature while a superclass supplies the JVM method.
 * The child keeps its logical call and defaults. The JVM method governs all other receivers. */
internal class ClassMethodBody(
    private val child: Class<*>,
    private val logical: GeneratedFunction,
    private val physical: GeneratedFunction,
) : (Arguments) -> Any? {
    override fun invoke(args: Arguments): Any? {
        val target = if (child.isInstance(args[0])) logical else physical
        // The parent binder already wraps failures from wide inherited defaults.
        if (target.delegatesDefaults && args.any(::isOmitted)) return target.body(args)
        return target.invoke(args, args)
    }
}

/** A sibling can enter the interface default stub but cannot call the class forwarding method. */
internal class ForwardingBody(
    private val owner: Class<*>, private val target: (Arguments) -> Any?,
) : (Arguments) -> Any? {
    override fun invoke(args: Arguments): Any? {
        if (!owner.isInstance(args[0]) && args.none(::isOmitted)) {
            if (args[0] == null) throw NullPointerException()
            throw IllegalArgumentException()
        }
        return target(args)
    }
}
