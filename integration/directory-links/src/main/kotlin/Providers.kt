package links

import io.heapy.reflekt.index.*
import kotlin.reflect.KClass

class Aa
class BB
class Shadow
class Optional
class After
class Neighbor

val registrations = mutableListOf<Int>()

internal fun IndexSink.type(type: KClass<*>, tag: String) = addType(type, tag, "", null, 0, null) {}

@ReflektIndexMetadata(Version.FORMAT, "links.Aa\nlinks.Shadow\nlinks.Optional")
class ReflektIndex_000000000000000000000001 : ReflektIndex {
    override fun formatVersion() = Version.FORMAT
    override fun register(sink: IndexSink) {
        registrations += 1
        sink.type(Aa::class, "first")
        sink.type(Shadow::class, "first")
        sink.type(Optional::class, "first")
    }
}

@ReflektIndexMetadata(Version.FORMAT, "links.BB")
class ReflektIndex_000000000000000000000002 : ReflektIndex {
    override fun formatVersion() = Version.FORMAT
    override fun register(sink: IndexSink) {
        registrations += 2
        sink.type(BB::class, "before")
    }
}

@ReflektIndexMetadata(Version.FORMAT, "links.Neighbor")
class ReflektIndex_000000000000000000000004 : ReflektIndex {
    override fun formatVersion() = Version.FORMAT
    override fun register(sink: IndexSink) {
        registrations += 4
        sink.type(Neighbor::class, "neighbor")
    }
}
