package cases

import cases.parent.Parent
import cases.parent.Route
import kotlin.reflect.KClass
import kotlin.reflect.full.declaredMemberFunctions
import kotlin.reflect.full.memberFunctions
import kotlin.reflect.full.memberProperties

class ChildOfHidden : Parent() { fun own() = 2 }

private fun route(annotations: List<Annotation>) = annotations.filterIsInstance<Route>().single().value.java.name

private fun inspectHidden(type: KClass<*>, sample: Any) {
    val parents = type.supertypes.map { (it.classifier as KClass<*>).simpleName }
    val declared = type.declaredMemberFunctions.map { it.name }
    val level = type.memberProperties.single { it.name == "level" }
    val run = type.memberFunctions.single { it.name == "run" }
    val move = type.memberFunctions.single { it.name == "move" }
    println("case hidden-parent " + listOf(parents, declared, run.call(sample), run.annotations.single().annotationClass.simpleName,
        route(move.annotations), route(move.parameters.last().annotations), move.call(sample, 2),
        level.annotations.single().annotationClass.simpleName, route(level.getter.annotations), level.call(sample)))
}

fun compareHiddenParent() = inspectHidden(ChildOfHidden::class, ChildOfHidden())
