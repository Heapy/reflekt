package io.heapy.reflekt.index

/** Non-null index values. Compute outside the monitor, including on reentry, and keep only the first success. */
internal class Publication<T : Any>(initializer: () -> T) : Lazy<T> {
    @Volatile private var compute: (() -> T)? = initializer
    @Volatile private var result: T? = null

    override val value: T get() = result ?: publish(compute?.invoke())
    override fun isInitialized(): Boolean = result != null

    @Synchronized private fun publish(candidate: T?): T = result ?: checkNotNull(candidate).also {
        result = it
        compute = null
    }
}
