package boundary

import external.Formatter
import external.Header

@Header
class Default

@Header(channel = "jobs")
class Custom

@Header(channel = "batch", count = 9)
class Fixed

private fun List<Annotation>.describe() = Formatter.render(filterIsInstance<Header>().single())

fun main() {
    val inherited = Default::class.annotations.describe()
    val mixed = Custom::class.annotations.describe()
    val explicit = Fixed::class.annotations.describe()
    println("headers.schema|$inherited|$mixed|$explicit")
}
