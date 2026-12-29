package boundary

@get:JvmName("readTitle")
val title = "desk"

@get:JvmName("level")
@set:JvmName("updateLevel")
var priority = 1
    set(value) { field = value.coerceIn(1, 5) }

val String.label get() = "$title/$this"

val excluded = "private"

val publish: () -> String get() = { "$title:$priority" }
