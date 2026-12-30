package external

object State {
    val events = mutableListOf<String>()
}

enum class Region { LOCAL; init { State.events += "region" } }
enum class Origin { SERVER; init { State.events += "origin" } }
enum class Access { PUBLIC; init { State.events += "access" } }
enum class Kind { TEXT; init { State.events += "kind" } }

annotation class Host(val region: Region)
annotation class Input(val origin: Origin)
annotation class Open(val access: Access)
annotation class Encoding(val kind: Kind)

@Host(Region.LOCAL) open class Transport
@Input(Origin.SERVER) interface Source
@Open(Access.PUBLIC) interface Channel : Source {
    fun send(): String
}
@Encoding(Kind.TEXT) class Format
