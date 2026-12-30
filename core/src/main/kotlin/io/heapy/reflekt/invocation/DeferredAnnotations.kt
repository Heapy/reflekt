package io.heapy.reflekt.invocation

// An enum initializer may itself query a member. Never enter user code
// while holding a publication lock, including on the grouped read path.
internal class DeferredAnnotations(
    private val beforeRead: ((DeferredAnnotations) -> Unit)?,
    load: () -> List<Annotation>,
) : AbstractList<Annotation>() {
    companion object {
        @JvmStatic fun materialize(rows: List<Annotation>?): List<Annotation>? =
            if (rows is DeferredAnnotations) rows.read() else rows
    }

    val values by lazy(LazyThreadSafetyMode.PUBLICATION, load)
    val independent get() = beforeRead == null

    fun read(): List<Annotation> {
        beforeRead?.invoke(this)
        return values
    }

    override val size get() = read().size
    override fun get(index: Int) = read()[index]
}
