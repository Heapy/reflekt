package raw

open class MethodParent {
    @JvmName("renamed") internal fun hidden() = 7
    fun hidden(value: String) = value
    val visible = 8
}

open class PropertyParent {
    internal open val hidden = 9
    fun visible() = 10
}

open class PublicParent : PropertyParent() {
    public override val hidden = 11
}

open class MutableParent : PropertyParent() {
    public override var hidden = 12
}

open class CollisionParent {
    internal open fun key() = 81
    internal open val answer: Int get() = 82
}

open class PublishedParent {
    @PublishedApi internal open fun key() = 91
}
