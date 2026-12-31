package boundary

import io.heapy.reflekt.index.indexedEntry
import io.heapy.reflekt.model.ClassOperation
import io.heapy.reflekt.model.ClassOperation.*
import io.heapy.reflekt.resolution.indexedCallable
import io.heapy.reflekt.resolution.resolve
import io.heapy.reflekt.selection.Unavailable
import kotlin.reflect.*
import kotlin.reflect.full.*

// Saved route numbers are positions in this runtime's Full listing.
private fun layout(type: KClass<*>, oracle: Boolean): String {
    val provider = if (oracle) null else indexedEntry(type) ?: return "absent"
    fun verify(operation: ClassOperation, reference: Collection<KCallable<*>>): String {
        fun key(call: KCallable<*>, view: KCallable<*>): String {
            val kind = when (call) {
                is KMutableProperty<*> -> "var"
                is KProperty<*> -> "val"
                else -> "fun"
            }
            val args = view.parameters.filter { it.kind != KParameter.Kind.INSTANCE }.map { param ->
                val t = (param.type.classifier as KClass<*>).simpleName
                "${param.kind}:${param.name}:$t:${param.type.isMarkedNullable}:${param.isOptional}:${param.isVararg}"
            }
            val result = view.returnType
            val typeName = (result.classifier as KClass<*>).simpleName
            return "$kind:${call.name}:${view.visibility}:$args:$typeName:${result.isMarkedNullable}:${view.isSuspend}"
        }
        val table = provider?.resolve(operation)
        if (table === Unavailable) return "-"
        val routeIds = reference.map { key(it, it) }
        // Full 2.5 can swap a property and a function sharing a name in members.
        // Save declared routes in their declaredMembers order, followed by inherited routes.
        val expected = if (operation == MEMBERS) {
            val declared = type.declaredMembers
            val ordered = declared + reference.filter { it !in declared }
            check(ordered.map { it.name } == reference.map { it.name })
            ordered.map { key(it, it) }
        } else routeIds
        val current = if (oracle) expected else (table as Collection<*>).map {
            val item = it as KCallable<*>
            key(item, indexedCallable(item))
        }
        return "${current.size}:${current.sorted() == routeIds.sorted()}:${current == expected}"
    }
    return listOf(
        verify(MEMBERS, type.members),
        verify(DECLARED_MEMBERS, type.declaredMembers),
        verify(MEMBER_FUNCTIONS, type.memberFunctions),
        verify(MEMBER_PROPERTIES, type.memberProperties),
    ).joinToString("/")
}

private fun render(value: Any?): String = when {
    value === Unavailable -> "-"
    value is Collection<*> -> value.map(::render).sorted().toString()
    value is KClass<*> -> value.simpleName ?: "anonymous"
    value is KProperty<*> -> "property " + value.name
    value is KFunction<*> -> "function " + value.name
    value is KTypeParameter -> value.name
    value is KType -> {
        val arguments = if (value.arguments.isEmpty()) "" else value.arguments.joinToString(",", "<", ">") {
            it.type?.let(::render) ?: "*"
        }
        val role = if (value.hasAnnotation<ExtensionFunctionType>()) "receiver " else ""
        role + render(value.classifier) + arguments + if (value.isMarkedNullable) "?" else ""
    }
    value is Segment -> value.path
    else -> value.toString()
}

private fun catalog(oracle: Boolean): String {
    fun KClass<*>.read(operation: ClassOperation, full: KClass<*>.() -> Any?): String {
        if (oracle) return render(full())
        val entry = indexedEntry(this) ?: return "absent"
        return render(entry.resolve(operation))
    }
    val section = Section::class
    val article = Section.Article::class
    return listOf(
        section.read(NESTED_CLASSES) { nestedClasses },
        section.read(SEALED_SUBCLASSES) { sealedSubclasses },
        section.read(COMPANION_OBJECT) { companionObject },
        section.read(STAR_PROJECTED_TYPE) { starProjectedType },
        section.read(TYPE_PARAMETERS) { typeParameters },
        section.read(SUPERTYPES) { supertypes },
        article.read(ALL_SUPERTYPES) { allSupertypes },
        article.read(ALL_SUPERCLASSES) { allSuperclasses },
        article.read(ANNOTATIONS) { annotations },
        Button::class.read(SUPERTYPES) { supertypes },
        Field::class.read(SUPERTYPES) { supertypes },
        ViewMode::class.read(STATIC_FUNCTIONS) { staticFunctions },
        ViewMode::class.read(STATIC_PROPERTIES) { staticProperties },
    ).joinToString("/")
}

private fun inputs(oracle: Boolean): String {
    val type = Form::class
    val call = if (oracle) type.members.single { it.name == "submit" } else {
        val rows = indexedEntry(type)?.resolve(MEMBERS) as? Collection<*> ?: return "absent"
        indexedCallable(rows.filterIsInstance<KCallable<*>>().single { it.name == "submit" })
    }
    val slots = call.parameters.drop(1)
    val types = slots.joinToString("/") {
        val parameter = it.type
        val item = if (parameter.classifier == List::class) parameter.arguments.single().type!! else parameter
        "${it.name}:${item.findAnnotation<Hint>()?.text}:${item.hasAnnotation<ExtensionFunctionType>()}"
    }
    val defaults = slots.filter { it.isOptional }.map { it.name }
    val repeated = slots.filter { it.isVararg }.map { it.name }
    return "$types/$defaults/$repeated"
}

fun main(args: Array<String>) {
    val oracle = args.single() == "oracle"
    val rows = listOf(Base::class, Screen::class, Labels::class).map { layout(it, oracle) }
    println("routing|" + (rows + catalog(oracle) + inputs(oracle)).joinToString("|"))
}
