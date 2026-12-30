package io.heapy.reflekt.invocation

/** Only failed conversions initialize this policy. No target is probed or retried. */
internal class ConversionErrors(version: String?, implementation: String?) {
    // JDK 18 introduced method-handle reflection. JDK 22 removed native accessors.
    private val detailed = when (version?.toIntOrNull()) {
        in 18..21 -> implementation != "false" && implementation != "fields"
        in 22..Int.MAX_VALUE -> true
        else -> false
    }

    fun argument(error: IllegalArgumentException, value: Any?, constructor: Boolean): IllegalArgumentException {
        if (value == null) {
            if (detailed && error.cause == null) error.initCause(NullPointerException())
        } else if (constructor) construction(error)
        return error
    }

    fun construction(failure: Throwable): Throwable {
        if (detailed && failure is IllegalArgumentException && failure.cause == null) failure.initCause(ClassCastException())
        return failure
    }

    companion object {
        val current = ConversionErrors(
            System.getProperty("java.specification.version"),
            System.getProperty("jdk.reflect.useDirectMethodHandle"),
        )
    }
}

/** Generated guards call this only after a primitive conversion failed. */
public fun rejectPrimitive(value: Any?): Nothing =
    throw ConversionErrors.current.argument(IllegalArgumentException(), value, constructor = false)

/** A typed constructor has evaluated NEW but has not entered the user body. */
public fun constructionFailure(failure: Throwable): Throwable = ConversionErrors.current.construction(failure)
