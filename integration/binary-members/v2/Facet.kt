package raw

interface Facet {
    fun added() = 4
    fun fixed(number: Int) = number + 1
    val extra get() = 1
}
