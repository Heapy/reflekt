package io.heapy.reflekt.invocation

// An enum initializer may itself query a member. Never enter user code
// while holding a publication lock, including on the grouped read path.
internal class DeferredAnnotations(
    private val beforeRead: ((DeferredAnnotations) -> Unit)?,
    private val descriptorRead: ((DeferredAnnotations) -> Unit)? = null,
    load: () -> List<Annotation>,
) : AbstractList<Annotation>() {
    companion object {
        @JvmStatic fun materialize(rows: List<Annotation>?, descriptor: Boolean = false): List<Annotation>? =
            if (rows is DeferredAnnotations) rows.read(descriptor) else rows
    }

    val values by lazy(LazyThreadSafetyMode.PUBLICATION, load)
    val independent get() = beforeRead == null

    fun read(descriptor: Boolean = false): List<Annotation> {
        val prepare = if (descriptor && descriptorRead != null) descriptorRead else beforeRead
        prepare?.invoke(this)
        return values
    }

    override val size get() = read().size
    override fun get(index: Int) = read()[index]
}
