package injected

class Explosive {
    companion object { init { throw State.initial } }
}
