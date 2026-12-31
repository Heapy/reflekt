package boundary

class Owner {
    fun visible(): Int = 1
    private fun hidden(): Int = 2
    private class Entry(val key: String)
    fun Entry() = Entry("item").key
}
