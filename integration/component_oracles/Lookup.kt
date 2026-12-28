package contract

fun lookupName(type: kotlin.reflect.KClass<*>) = type.members.single { it.name == "target" }
fun lookupReverse(type: kotlin.reflect.KClass<*>) = type.members.single { "other" == it.name }
fun lookupConstructor(type: kotlin.reflect.KClass<*>) = type.constructors.single()

// Negative examples
fun lookupDynamic(type: kotlin.reflect.KClass<*>, name: String) = type.members.single { it.name == name }
fun lookupDifferent(type: kotlin.reflect.KClass<*>) = type.members.single { it.name.startsWith("other") }
fun lookupBare(type: kotlin.reflect.KClass<*>) = type.members.single()
fun lookupSideEffect(type: kotlin.reflect.KClass<*>) = type.members.single { println(it.name); it.name == "other" }
fun lookupForeign(values: List<kotlin.reflect.KCallable<*>>) = values.single { it.name == "other" }
fun lookupFirst(type: kotlin.reflect.KClass<*>) = type.members.first { it.name == "other" }
fun lookupCtorPredicate(type: kotlin.reflect.KClass<*>) = type.constructors.single { it.name == "other" }

fun lookupType(type: kotlin.reflect.KClass<*>) = type.members.single { it.name != "hello" }
fun lookupNameRead(type: kotlin.reflect.KClass<*>, foreign: kotlin.reflect.KCallable<*>) =
    type.members.single { foreign.name == "other" }
fun lookupReference(type: kotlin.reflect.KClass<*>) = type.members.single { it.name === "hello" }
fun lookupArray(values: Array<kotlin.reflect.KCallable<*>>) = values.single()
fun lookupList(values: List<kotlin.reflect.KCallable<*>>) = values.single()
