package io.heapy.reflekt.types

import kotlin.reflect.full.allSuperclasses

open class Parent
class Child : Parent()

// The unindexed query needs the runtime overload taking compiled branches.
fun linkedSuperclasses(value: String): List<String> = listOf(value)
fun parents() = Child::class.allSuperclasses
