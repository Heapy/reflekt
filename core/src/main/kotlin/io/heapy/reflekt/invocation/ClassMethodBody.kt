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
        return target.invoke(args, args)
    }
}
