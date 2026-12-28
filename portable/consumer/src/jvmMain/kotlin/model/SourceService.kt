package model

@Retention(AnnotationRetention.SOURCE)
private annotation class InternalTag

@Retention(AnnotationRetention.SOURCE)
annotation class PublicTag

@Retention(AnnotationRetention.BINARY)
annotation class BinaryTag

annotation class RuntimeTag

@BinaryTag @InternalTag @RuntimeTag @PublicTag
class SourceService

fun sourceMarkers() = listOf(BinaryTag::class, InternalTag::class, RuntimeTag::class, PublicTag::class)
