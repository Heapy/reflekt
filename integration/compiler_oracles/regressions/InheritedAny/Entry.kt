package boundary

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.VALUE_PARAMETER)
annotation class Mark

interface Entry {
    @Mark override fun equals(@Mark other: Any?): Boolean
    @Mark override fun hashCode(): Int
    @Mark override fun toString(): String
    @Mark fun match(@Mark other: Any?): Boolean
}
