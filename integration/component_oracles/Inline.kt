package contract

annotation class Check(vararg val words: String)
class Plain
class ConstructorOnly @Check(/* repeated */) constructor()
@Check(/* repeated */) class OnClass
class OnMember {
    @Check(/* repeated */) fun bulky(): Int = 31
}
