package domain

import publish.CompileOnlyMarker

@Retention(AnnotationRetention.SOURCE)
annotation class SourceSignal

@Retention(AnnotationRetention.BINARY)
annotation class BinarySignal

private annotation class HiddenSignal

annotation class PublicSignal

@SourceSignal @BinarySignal @HiddenSignal @PublicSignal
class Published(val key: String = "default")

@CompileOnlyMarker @PublicSignal
object CompanionEntry

@BinarySignal @SourceSignal
class Alternate

class Blank
