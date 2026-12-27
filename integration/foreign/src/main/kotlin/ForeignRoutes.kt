package foreign

@Target(AnnotationTarget.ANNOTATION_CLASS)
annotation class Route

@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.ANNOTATION_CLASS)
annotation class BinaryRoute

@Route
@BinaryRoute
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
annotation class Remote

@Route
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class Hidden

@Target(AnnotationTarget.ANNOTATION_CLASS)
annotation class Toggle

@Toggle
@Target(AnnotationTarget.FUNCTION)
annotation class Local
