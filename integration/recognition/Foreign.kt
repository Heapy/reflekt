package kotlinx.reflect.lite.foreign

// An unrelated enum under Lite's package still needs the ordinary unknown-operation diagnostic.
enum class KVisibility {
    EXAMPLE;

    fun unrelated() = "signal"
}

var uses = 0

fun external(): List<String> {
    uses++
    check(++uses == 2)
    return listOf(
        KVisibility.EXAMPLE.unrelated(),
        Legacy.staticApi(),
        Legacy.EXAMPLE.inheritedApi(),
        Legacy.valueOf(1),
    )
}
