package boundary

class Product {
    val annotations = "labels"
    fun call(name: String): String = name
}

fun main() {
    val product = Product()
    val label = product.annotations
    val selected = product.call("parcel")
    val metadata = Product::class.annotations
    val finalType = Product::class.isFinal
    kotlin.io.println("product|$label|$selected|$metadata|$finalType")
}
