package contract

class Plain
class Current : contract.stored.Previous()
private class Hidden
internal class Internal
open class Parent

interface Marker
interface Second
interface Layer : Marker
interface Action { fun start(): Int }
interface State { val value: Int }

class Quiet : Parent(), Marker
class Layered : Parent(), Layer
class Busy : Parent(), Action { override fun start() = 0 }
class Stateful : Parent(), State { override val value = 2 }
class Both : Marker, Second

class Facade { companion object Named }
class PrivateFacade { private companion object Hidden }
class Platform : java.util.ArrayList<String>()
open class Standard : AbstractList<String>() {
    override val size = 0
    override fun get(index: Int): String = error("empty")
}
class Derived : Standard()

fun localType(): Any {
    class Local
    return Local()
}
