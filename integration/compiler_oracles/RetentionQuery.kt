package query
import sample.Model

fun main() {
    println("retention|${canary()}|${Model::class.annotations.size}")
}
