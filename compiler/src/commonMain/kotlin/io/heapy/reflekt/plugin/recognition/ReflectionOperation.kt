package io.heapy.reflekt.plugin.recognition

import io.heapy.reflekt.model.ClassOperation
import java.net.URLEncoder

internal enum class Surface(val namespace: String) {
    KOTLIN("kotlin.reflect"),
    LITE("kotlinx.reflect.lite"),
    DSL("io.heapy.reflekt.Reflekt"),
    JAVA("java.lang"),
}

internal enum class Form { GET, SET, FUNCTION }

/** Kotlin IR identity before JVM name mangling. A star denotes a type parameter, never a wildcard match. */
internal data class Signature(
    val container: String,
    val receiver: String,
    val name: String,
    val form: Form,
    val result: String,
    val typeParameters: Int = 0,
    val parameters: List<String> = emptyList(),
    val suspending: Boolean = false,
)

// Only K* dispatch methods have this exemption. A package extension may share the same name.
internal fun Signature.isOrdinaryMethod(api: String): Boolean =
    form == Form.FUNCTION && container.startsWith("$api.K") && when (name) {
        "equals", "hashCode", "toString", "invoke" -> true
        else -> false
    }

internal data class ReflectionOperation(
    val surface: Surface, val signature: Signature, val rule: Rule, val since: KotlinVersion? = null,
)

/** Version-independent IR key shared by diagnostics and the verified release inventory. */
internal fun ReflectionOperation.key(): String = with(signature) {
    listOf(surface, container.field(), receiver.field(), form, name.field(), typeParameters,
        parameters.joinToString(",") { it.field() }, result.field(), suspending).joinToString("|")
}

// Unsupported overloads can contain arbitrary Kotlin backtick names. Preserve structural separators.
private fun String.field(): String {
    if (none { it.isWhitespace() || it == '|' || it == '%' || it == ',' }) return this
    return URLEncoder.encode(this, Charsets.UTF_8.name()).replace("+", "%20")
}

/** Static capabilities. The resolver chooses one concrete path for a particular call site. */
internal sealed interface Rule {
    data class ClassQuery(val operation: ClassOperation) : Rule
    data class Helper(
        val function: String, val arguments: TypeArguments = TypeArguments.COPY,
        val literal: LiteralOperation? = null, val mayFallback: Boolean = true,
    ) : Rule
    data class Callable(val functionOnly: Boolean = false) : Rule
    enum class Intrinsic : Rule { SIMPLE_NAME, QUALIFIED_NAME, IS_INSTANCE, CLASS_OF, CONSTRUCTOR }
    data object Adapter : Rule
    data object Catalog : Rule
    data object Standard : Rule
    data object Unsupported : Rule
}

internal enum class LiteralOperation { CAST, SAFE_CAST, LITE_CLASS }

internal enum class TypeArguments { COPY, RECEIVER, ERASED_CAST, NARROW_RESULT }

internal const val ANY = "kotlin.Any"
internal const val BOOLEAN = "kotlin.Boolean"
internal const val STRING = "kotlin.String"
internal const val UNIT = "kotlin.Unit"
internal const val INT = "kotlin.Int"
internal const val VARARGS = "kotlin.Array..."
internal const val MAP = "kotlin.collections.Map"
internal const val LIST = "kotlin.collections.List"
internal const val COLLECTION = "kotlin.collections.Collection"
internal const val CLASS = "kotlin.reflect.KClass"
internal const val FUNCTION_TYPE = "kotlin.Function1"
internal const val JAVA_CLASS = "java.lang.Class"
internal const val JVM = "java.lang.reflect"
