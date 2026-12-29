package external

class Defaulted(val key: String = "default")
class Required(val key: String)

class Mixed(val key: String = "mixed") {
    private constructor(n: Int) : this(n.toString())
}

class Fork(val key: String = "wrong") {
    private constructor(n: Int = 0) : this(n.toString())
}

class Ambiguous(val key: String = "primary") {
    constructor(n: Int = 1) : this("secondary-$n")
}

class Partial(val id: Int = 0, val key: String) {
    constructor(key: String, id: Int = 1) : this(id, key)
}
