package injected

import io.heapy.reflekt.index.IndexSink
import io.heapy.reflekt.index.ReflektDirectory
import io.heapy.reflekt.index.ReflektIndex
import io.heapy.reflekt.index.lookup

internal class Retry
internal class Partial

internal object State {
    var attempts = 0
    var providers = 0
    val error = LinkageError("failed registration")
    val initial = IllegalStateException("failed initialization")
    val mode = System.getProperty("scenario")
    val format = System.getProperty("format").toInt()
}

internal class Manual : ReflektDirectory(1) {
    init { State.providers++ }
    override fun formatVersion() = if (State.mode == "staleDirectory") -1 else State.format
    override fun file(name: String) = if (name == "injected.Retry" || name == "injected.Partial") 0 else -1
    override fun provider(index: Int): ReflektIndex = FileIndex()
}

private class FileIndex : ReflektIndex {
    override fun formatVersion() = if (State.mode == "staleFile") -1 else State.format
    override fun register(sink: IndexSink) {
        State.attempts++
        if (State.attempts == 1 && State.mode in listOf("fail", "recursive")) {
            sink.addType(Partial::class, "", "", null, 0, null) {}
            if (State.mode == "recursive") lookup.entry(Retry::class)
            throw State.error
        }
        sink.addType(Retry::class, "", "", null, 0, null) {}
    }
}
