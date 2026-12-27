package kotlinx.reflect.lite.foreign

// An unrelated enum under Lite's package still needs the ordinary unknown-operation diagnostic.
enum class KVisibility {
    EXAMPLE;

    fun unrelated() = "signal"
}

fun external() = listOf(
    KVisibility.EXAMPLE.unrelated(),
    Legacy.staticApi(),
    Legacy.EXAMPLE.inheritedApi(),
    Legacy.valueOf(1),
)
