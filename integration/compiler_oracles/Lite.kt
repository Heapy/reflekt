package boundary

import kotlinx.reflect.lite.KVisibility
import kotlinx.reflect.lite.jvm.kotlin

class Plain

fun main() {
    val data = Plain::class.java.kotlin.isData
    val public = KVisibility.valueOf("PUBLIC")
    val matches = KVisibility.values().count { it.name == public.name }
    println("lite.literal|$data|$matches")
}
