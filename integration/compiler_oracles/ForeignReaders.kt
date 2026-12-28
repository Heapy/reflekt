package boundary

import foreign.Hidden
import foreign.Public
import foreign.Layers

@Hidden class Default
@Hidden(Int::class) class Supplied
@Public class Visible
@Layers class Rows
@Layers([Hidden(Long::class)]) class Changed

fun main() {
    val hidden = Default::class.annotations.filterIsInstance<Hidden>().single().token.java.name
    val explicit = Supplied::class.annotations.filterIsInstance<Hidden>().single().token.java.name
    val public = Visible::class.annotations.filterIsInstance<Public>().single().token.java.name
    val layers = Rows::class.annotations.filterIsInstance<Layers>().single().fields.map { it.token.java.name }
    val changed = Changed::class.annotations.filterIsInstance<Layers>().single().fields.map { it.token.java.name }
    println("foreign.readers|$hidden|$explicit|$public|$layers|$changed")
}
