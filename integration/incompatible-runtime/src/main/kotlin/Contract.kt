package io.heapy.reflekt

@Retention(AnnotationRetention.BINARY)
annotation class ReflektIndexMetadata(val format: Int, val names: String = "")

@ReflektIndexMetadata(-1)
interface ReflektIndex
