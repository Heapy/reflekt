package cases.parent

import kotlin.reflect.KClass

private annotation class Hook
private class Token { companion object { init { error("private token initialized") } } }
annotation class Route(val value: KClass<*>)

open class Parent {
    @Hook @get:Route(Token::class)
    open val level get() = 4
    @Hook open fun run() = 1
    @Route(Token::class)
    open fun move(@Route(Token::class) count: Int) = count + 1
}
