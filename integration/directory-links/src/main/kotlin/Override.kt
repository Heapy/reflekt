package links

import io.heapy.reflekt.index.*

@ReflektIndexMetadata(Version.FORMAT, "links.After\nlinks.Shadow\nlinks.Optional")
class ReflektIndex_000000000000000000000003 : ReflektIndex {
    override fun formatVersion() = Version.FORMAT
    override fun register(sink: IndexSink) {
        registrations += 3
        sink.type(After::class, "after")
        sink.type(Shadow::class, "last")
        try {
            sink.type(Optional::class, foreign.Base::class.java.name)
        } catch (missing: NoClassDefFoundError) {
            unavailableDeclaration(missing, "links.Optional")
        }
    }
}
