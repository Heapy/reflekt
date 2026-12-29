package boundary

@Target(AnnotationTarget.ANNOTATION_CLASS)
annotation class Endpoint

@Endpoint
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.PROPERTY_GETTER,
    AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class Route

@Endpoint
@Retention(AnnotationRetention.BINARY)
annotation class Draft

open class Base {
    @Route fun inherited() = "base"
    @Route open fun replace() = "base"
}

@Route
class Controller(@property:Route val title: String, @param:Route val size: Int) : Base() {
    @get:Route var label: String? = title
    @Draft var count = size
    @Route private val secret = "local"
    @Route val String.display get() = this + title

    override fun replace() = title
    @Route fun render(id: Int) = id.toString()
    @Draft fun render(id: String) = id
    @Route internal suspend fun update(value: String?) = value
    @Route private fun reset() = Unit
    fun String.route() = this + label
}
