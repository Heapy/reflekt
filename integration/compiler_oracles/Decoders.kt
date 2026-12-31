package boundary

class Decoder<in Source : CharSequence, out Value : Number, Key : Comparable<Key>>(
    val default: Value,
    val keys: List<Key?>,
) {
    fun read(input: Source): Value = default
    fun <T> merge(key: Key, value: T?, sink: MutableList<in T>): Pair<Value, T?>
        where T : CharSequence, T : Comparable<T> {
        if (key in keys && value != null) sink.add(value)
        return default to value
    }
    fun <T : Comparable<T>> merge(tags: List<*>, values: Array<T?>): T? = values.getOrNull(tags.size)
    fun <A : CharSequence, B : Comparable<A>> pair(label: A?, code: B): Pair<B, A?> = code to label
}
