package typed

import io.heapy.reflekt.portable.catalogOf
import library.Local
import library.Service
import library.Visible
import markers.LintHint
import observer.observe

fun main() {
    val expected = listOf(Visible::class, LintHint::class, Local::class)
    check(observe() == expected)
    val selected = catalogOf(Service::class).annotatedWith(LintHint::class).single()
    check(selected.type == Service::class && selected.annotations == expected)
    val catalog = catalogOf(Service::class)
    check(catalog.annotatedWith(LintHint::class).single().annotations == expected)
    println("Direct SOURCE marker OK")
}
