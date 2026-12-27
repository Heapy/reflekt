package app

import api.Dependency
import kotlin.reflect.full.createInstance

fun library() = try {
    Dependency::class.createInstance().label
} catch (error: IllegalArgumentException) {
    error.javaClass.simpleName
}
