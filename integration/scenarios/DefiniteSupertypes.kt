package cases

import kotlin.reflect.*
import kotlin.reflect.full.*

interface RootArg<T>
interface ParentArg<T> : RootArg<T & Any>
class OpenArg<S> : ParentArg<S>
class ClosedArg<S : Any> : ParentArg<S>
class MaybeArg<S : CharSequence?> : ParentArg<S>
class TextArg : ParentArg<String?>
class ConcreteArg : ParentArg<String>
class ReboundArg<U : Any, S : U> : ParentArg<S>
class OpenListArg<S> : ParentArg<MutableList<S>?>
class NonNullListArg<S> : ParentArg<List<S>>

fun compareDefiniteSupertypes() {
    val classes = listOf(
        OpenArg::class, ClosedArg::class, MaybeArg::class, TextArg::class, ConcreteArg::class,
        ReboundArg::class, OpenListArg::class, NonNullListArg::class,
    )
    for (cls in classes) {
        val supertypes = cls.allSupertypes
        val root = supertypes.single { it.classifier == RootArg::class }
        val parent = supertypes.single { it.classifier == ParentArg::class }
        val original = parent.arguments.single().type!!
        val instantiated = root.arguments.single().type!!
        println("case dnn-path ${cls.simpleName} " + listOf(
            original == instantiated, original.isSubtypeOf(instantiated), instantiated.isSubtypeOf(original),
            instantiated.isSubtypeOf(typeOf<Any>()), instantiated.isMarkedNullable,
            instantiated.classifier == original.classifier, instantiated == original,
            instantiated == typeOf<String>(), instantiated.isSubtypeOf(typeOf<List<*>>()),
            instantiated.isSubtypeOf(typeOf<MutableList<*>>()), instantiated.arguments == original.arguments,
        ))
    }
}
