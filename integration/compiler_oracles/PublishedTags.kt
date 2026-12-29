package domain

@Retention(AnnotationRetention.SOURCE)
annotation class Preview

@Retention(AnnotationRetention.BINARY)
annotation class Packed

annotation class Enabled

@Preview @Packed @Enabled
class Read

@Enabled @Preview
object Write

@Packed
class Inspect

class Skip
