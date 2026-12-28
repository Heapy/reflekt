package io.heapy.reflekt.index

/** Build-time input to the Gradle linker. The runtime never reads annotations to locate an index. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
public annotation class ReflektIndexMetadata(val format: Int, val names: String = "")

/** Gradle generates a name switch and direct constructor calls for each group of source files. */
public abstract class ReflektDirectory(public val size: Int) : ReflektIndex {
    /** Return true only for an immutable mapping. Otherwise name misses retry until catalog publication. */
    public open fun hasFixedNames(): Boolean = false
    public abstract fun file(name: String): Int
    public abstract fun provider(index: Int): ReflektIndex
    final override fun register(sink: IndexSink) {
        for (position in 0 until size) {
            val index = provider(position)
            index.validateFormat()
            index.register(sink)
        }
    }
}
