package boundary

annotation class Printable
interface Document
@Printable data class Sheet(val copies: Int = 2) : Document
@Printable open class Bundle<T : Number>(val amount: T) : Document
@Printable object Cover : Document
@Printable abstract class Template : Document
class Proof : Document

@Printable fun compose(text: String) = "[$text]"
@Printable fun copies(count: Int) = count + 1
@Printable fun <T> duplicate(item: T) = item
@Printable suspend fun queue(text: String) = text
fun unlisted() = "ignored"
