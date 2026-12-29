package boundary

// This reader is compiled once without a plugin and reused as-is for every trial.
private const val MEMBERS = "route:Int,route:String,submit:String,count:Int,topic:String"
private const val ARGUMENTS = "code:VALUE:Int,code:VALUE:String,text:VALUE:String,"
private const val CONCRETE = "F,F,O,F,O,F,O,F,O"
private val parameters = mapOf(
    "InterfaceFirst" to "null:VALUE:Int,value:VALUE:String",
    "AbstractReceiver" to "null:VALUE:Int,value:VALUE:String",
    "ClassFirst" to "next:VALUE:Int,value:VALUE:String",
    "Explicit" to "next:VALUE:Int,next:VALUE:String",
)
private val declarations = mapOf(
    "ClassFirst" to listOf(CONCRETE, "-,class-only,class", "-,class-value,class-value", "-,class-property",
        "-,class-read", "-,class-write", "named,class-value"),
    "AbstractReceiver" to listOf("A,A,A,A,A,A,A,A,A", "interface-only,-,interface", "-,-,interface-value",
        "-,interface-property", "-,interface-read", "-,interface-write", "-,interface-value"),
    "Explicit" to listOf(CONCRETE, "-,class-only,local", "-,class-value,local-value", "-,-", "-,-", "-,-", "named,-"),
)

fun main() {
    val rows = published()
    val deviations = mutableListOf<String>()
    var dispatch = "absent"
    for ((owner, facts) in rows) {
        if (facts.getOrNull(0) != MEMBERS) deviations.add("$owner.members=" + facts.getOrNull(0))
        if (facts.getOrNull(1) != ARGUMENTS + parameters[owner]) deviations.add("$owner.arguments=" + facts.getOrNull(1))
        val values = facts.drop(2)
        // Do not infer the Full release from the observed flags. Emit the entire varying row.
        if (owner == "InterfaceFirst") dispatch = values.joinToString("/")
        else if (values != declarations[owner]) deviations.add("$owner=$values")
    }
    val origins = propertyOrigins() + "/" + abstractOrigins()
    println("method.owners|" + rows.map { it.first } + "|$deviations|$dispatch/$origins")
}
