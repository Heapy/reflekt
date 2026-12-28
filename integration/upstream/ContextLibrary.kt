package api

@Target(AnnotationTarget.VALUE_PARAMETER)
annotation class Mark(val text: String)

interface Contract {
    context(@Mark("key") key: Int)
    val String.empty: Int

    context(@Mark("key") key: Int)
    val @receiver:Mark("own") String.marked: Int
}
