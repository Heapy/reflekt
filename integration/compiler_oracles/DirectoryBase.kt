package sample

val events = mutableListOf<String>()
enum class Location { EU; init { events += "region" } }

@Region open class Depot
