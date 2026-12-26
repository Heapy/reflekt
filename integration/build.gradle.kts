plugins { kotlin("jvm") apply false }

subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
            if (project.name != "scale") compilerOptions.freeCompilerArgs.add("-Xverify-ir=error")
        }
    }
}
