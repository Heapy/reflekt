package minimal

internal fun unindexedIncrement(value: Int): Int = value + 1

@JvmRepeatable(Labels::class)
internal annotation class Label(val value: String)
internal annotation class Labels(val value: Array<Label>)

@Label("before")
@Label("after")
internal fun unindexedLabels() = Unit

internal open class Container<T>
internal class TextContainer : Container<String>()
