package query

fun main() {
    val lane = System.getProperty("lane", "ic")
    val fn = ::answer
    val prop = ::label
    check(fn == answerRef() && answerRef() == fn)
    check(prop == labelRef() && labelRef() == prop)
    check(leftFunction() != rightFunction() && leftProperty() != rightProperty())
    val initial = prop.call()
    prop.setter.call("changed")
    val output = listOf(fn.call(7), fn.callBy(emptyMap()), initial, labelRef().call(),
        leftFunction()(), rightFunction()(), leftProperty()(), rightProperty()())
    println("state $lane $output")
    if (lane == "plain") {
        // JVM7. A fresh Kotlin compilation emits an inaccessible file-part literal across packages.
        check(runCatching { foreign.function() }.exceptionOrNull() is IllegalAccessError)
        check(runCatching { foreign.property() }.exceptionOrNull() is IllegalAccessError)
    } else {
        check(foreign.function() == fn && foreign.function().call(40) == 41)
        check(foreign.property() == prop && foreign.property().call() == "changed")
    }
}
