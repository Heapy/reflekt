plugins {
    kotlin("jvm")
    application
}
dependencies { implementation(kotlin("reflect")) }
kotlin.sourceSets.main { kotlin.srcDir("../scenarios") }
application { mainClass = "cases.ScenariosKt" }
