package boundary

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY,
    AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class Label(val value: String)

interface Protocol {
    @Label("interface") fun submit(@Label("interface-value") text: String): String
    @Label("interface-only") fun route(code: Int): Int
    fun route(code: String): String

    @Label("interface-property")
    @get:Label("interface-read")
    @set:Label("interface-write")
    @setparam:Label("interface-value")
    var topic: String
    var count: Int
}

open class Service {
    @Label("class") open fun submit(@Label("class-value") text: String) = text
    fun route(code: Int) = code
    @Label("class-only") fun route(@Label("class-value") code: String) = code

    @Label("class-property")
    @get:Label("class-read")
    @set:Label("class-write")
    @setparam:Label("class-value")
    open var topic: String = ""
    var count: Int = 0
        set(@Label("named") next) { field = next }
}
