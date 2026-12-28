package boundary

import kotlin.reflect.full.allSupertypes
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.isSubtypeOf
import kotlin.reflect.full.valueParameters
import kotlin.reflect.typeOf

interface Value<T>
interface Parser<T> : Value<T & Any>
class TextParser : Parser<String?>

class Codec<T : Int?>(val seed: T & Any) {
    fun read(previous: T, token: T & Any, aliases: List<T & Any>, missing: T & Any = token): T & Any =
        previous ?: aliases.firstOrNull() ?: missing
}

fun main() {
    val type = Codec::class
    val token = type.typeParameters.single()
    val creator = type.constructors.single()
    val codec = creator.call(1)
    val read = type.declaredMemberFunctions.single()
    val (previous, required, aliases, missing) = read.valueParameters
    val element = aliases.type.arguments.single().type
    val shape = listOf(
        token.upperBounds.single() == typeOf<Int?>(),
        previous.type.classifier == required.type.classifier,
        previous.type == required.type,
        required.type == read.returnType,
        required.type == element,
        required.type == creator.parameters.single().type,
        previous.type.isSubtypeOf(typeOf<Any>()),
        required.type.isSubtypeOf(typeOf<Any>()),
        missing.isOptional,
    )
    val named = read.callBy(mapOf(
        read.parameters.first() to codec, previous to null, required to 2, aliases to emptyList<Int>(),
    ))
    val exact = read.call(codec, null, 2, emptyList<Int>(), 3)
    // A nullable Int bound stays boxed on the JVM. A Short cannot be widened into Integer.
    val boxed = try {
        creator.call(4.toShort()).seed.toString()
    } catch (_: IllegalArgumentException) {
        "rejected"
    }
    val parents = TextParser::class.allSupertypes.associateBy { it.classifier }
    val raw = parents.getValue(Parser::class).arguments.single().type!!
    val sure = parents.getValue(Value::class).arguments.single().type!!
    val wireType = listOf(
        raw == typeOf<String?>(), sure == typeOf<String>(), raw == sure,
        sure.classifier == String::class, sure.isMarkedNullable, sure.isSubtypeOf(typeOf<Any>()),
    )
    println("codec.definite|$shape|${codec.seed}:$named:$exact|$wireType|$boxed")
}
