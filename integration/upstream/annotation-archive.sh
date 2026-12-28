#!/usr/bin/env bash
# Run with matching kotlinc and kotlin on PATH. No compiler plugin or incremental build.
set -euo pipefail
mkdir -p build/upstream
out=$(mktemp -d build/upstream/annotation-archive.XXXXXX)
echo "artifacts $out"
cd "$out"
cat > Contract.kt <<'KOTLIN'
import kotlin.reflect.KClass

annotation class Mark(val type: KClass<*>)

interface Contract {
    @Mark(Array<Array<String>>::class)
    fun fetch() = 42
}
KOTLIN
cat > Client.kt <<'KOTLIN'
class Client : Contract

fun main(args: Array<String>) {
    fun Class<*>.payload() = getDeclaredMethod("fetch").getAnnotation(Mark::class.java).type.java.typeName
    val original = Contract::class.java.payload()
    val bridge = Client::class.java.payload()
    val inherited = Client::class.members.single { it.name == "fetch" }.annotations.filterIsInstance<Mark>().single()
    val full = inherited.type.java.typeName
    val lane = args.single()
    println("$lane original=$original bridge=$bridge full=$full")
    check(original == "java.lang.String[][]")
    check(bridge == if (lane == "separate") "java.lang.String" else original)
    check(full == if (KotlinVersion.CURRENT >= KotlinVersion(2, 5)) bridge else original)
}
KOTLIN
options=(-jvm-target 17 -jvm-default enable)
kotlinc "${options[@]}" Contract.kt Client.kt -d together
kotlin -classpath together ClientKt together
kotlinc "${options[@]}" Contract.kt -d api.jar
kotlinc "${options[@]}" Client.kt -classpath api.jar -d separate
kotlin -classpath api.jar:separate ClientKt separate
