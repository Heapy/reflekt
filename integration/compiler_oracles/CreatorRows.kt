package boundary

class Plain(val key: String = "default")

class Imported(val key: String = "local") {
    private constructor(code: Long) : this(code.toString())
    class Header
    private class Body
}

class Manual private constructor(val count: Int) {
    constructor() : this(5)
    private companion object Builder
}

class Published(val tag: String = "public") {
    companion object Builder
}

class Bound(val tag: String = "ready") {
    internal constructor(code: Int) : this(code.toString())
}

class Ambiguous(val tag: String = "first") {
    private constructor(code: Int = 6) : this(code.toString())
}
