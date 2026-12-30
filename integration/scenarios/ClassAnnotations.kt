package cases

import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance
import kotlin.reflect.full.declaredMembers
import kotlin.reflect.full.isSubclassOf

private val classReads = mutableListOf<String>()

enum class ClassFlag { YES; init { classReads += "owner" } }
enum class ParentFlag { YES; init { classReads += "parent" } }
enum class InterfaceFlag { YES; init { classReads += "interface" } }
enum class CreationFlag { YES; init { classReads += "creation" } }
enum class ConstructorFlag { YES; init { classReads += "constructor" } }
enum class RelationFlag { YES; init { classReads += "relation" } }

annotation class ReadClass(val value: ClassFlag = ClassFlag.YES)
annotation class ReadParent(val value: ParentFlag = ParentFlag.YES)
annotation class ReadInterface(val value: InterfaceFlag = InterfaceFlag.YES)
annotation class ReadCreation(val value: CreationFlag = CreationFlag.YES)
annotation class ReadConstructors(val value: ConstructorFlag = ConstructorFlag.YES)
annotation class ReadRelation(val value: RelationFlag = RelationFlag.YES)

@ReadParent open class HeaderParent
@ReadInterface interface HeaderContract
@ReadClass class HeaderChild : HeaderParent(), HeaderContract {
    fun ping() = "ok"
}

@ReadCreation class HeaderCreation
@ReadConstructors class HeaderConstructor
@ReadRelation class HeaderRelation

private fun declared(type: KClass<*>) = type.declaredMembers.single().name
private fun constructors(type: KClass<*>) = type.constructors.size

fun compareClassAnnotations() {
    val instance = HeaderChild()
    check(HeaderChild::class.simpleName == "HeaderChild" && HeaderChild::class.isInstance(instance))
    check(instance::ping.invoke() == "ok" && classReads.isEmpty())
    check(HeaderChild::class.isFinal)
    println("case class-annotations modifiers $classReads")
    check(declared(HeaderChild::class) == "ping")
    println("case class-annotations declared $classReads")
    check(HeaderChild::class.members.single { it.name == "ping" }.call(instance) == "ok")
    println("case class-annotations inherited $classReads")

    classReads.clear()
    check(HeaderCreation::class.createInstance()::class == HeaderCreation::class)
    check(constructors(HeaderConstructor::class) == 1)
    println("case class-annotations construction $classReads")
    classReads.clear()
    check(HeaderRelation::class.isSubclassOf(HeaderRelation::class) && classReads.isEmpty())
    check(HeaderRelation::class.isSubclassOf(Any::class))
    println("case class-annotations subclass $classReads")
}
