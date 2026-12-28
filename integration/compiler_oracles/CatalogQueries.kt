package boundary

import io.heapy.reflekt.portable.catalogOf
import kotlin.reflect.full.isSubclassOf

annotation class Registered
interface Task

class Group {
    @Registered data class Data(val key: String = "row") : Task
    @Registered object UnitTask : Task
    abstract class Abstract : Task
    class Generic<T> : Task
    inner class Inner : Task
    class Private private constructor() : Task
    class Required(val n: Int) : Task
}

fun main(args: Array<String>) {
    if (args.single() == "oracle") {
        val roots = listOf(Task::class, Group.Data::class, Group.UnitTask::class, Group::class)
        val subtypes = roots.filter { it != Task::class && it.isSubclassOf(Task::class) }
        val tagged = roots.filter { type -> type.annotations.any { it is Registered } }
        println("catalog.queries|${subtypes.map { it.simpleName }}|${tagged.map { it.simpleName }}|" +
            "${Group.Data::class.isData}|${Group.Data().key}|${Group.UnitTask::class.objectInstance === Group.UnitTask}|" +
            "${Group.Data::class.qualifiedName}|[Data, UnitTask]|true")
        return
    }
    val subtypes = catalogOf(Task::class, Group.Data::class, Group.UnitTask::class, Group::class, Group.Data::class)
        .subtypesOf(Task::class)
    val tagged = catalogOf(Task::class, Group.Data::class, Group.UnitTask::class, Group::class)
        .annotatedWith(Registered::class)
    val stored = catalogOf(Group.Data::class, Group.UnitTask::class, Task::class, Group.Generic::class,
        Group.Abstract::class, Group.Inner::class, Group.Private::class, Group.Required::class)
    val data = stored["boundary.Group.Data"]!!
    val task = stored["boundary.Group.UnitTask"]!!
    val factories = stored.types.filter { it.canCreate }.map { it.type.simpleName }
    val consistent = stored.subtypesOf(Task::class).map { it.type }.take(2) == subtypes.map { it.type } &&
        stored.annotatedWith(Registered::class).map { it.type } == tagged.map { it.type }
    println("catalog.queries|${subtypes.map { it.type.simpleName }}|${tagged.map { it.type.simpleName }}|" +
        "${data.isData}|${(data.create() as Group.Data).key}|${task.isObject && task.create() === Group.UnitTask}|" +
        "${data.qualifiedName}|$factories|$consistent")
}
