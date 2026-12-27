// Opt in explicitly. PIT and its JUnit bridge never enter a published runtime classpath.
project(":reflekt-core") {
    val pit = configurations.create("pit") {
        isCanBeConsumed = false
    }
    dependencies {
        add(pit.name, "org.pitest:pitest-command-line:1.31.1")
        add(pit.name, "org.pitest:pitest-junit5-plugin:1.2.3")
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        val tests = tasks.named<Test>("test")
        val report = rootProject.layout.buildDirectory.dir("reports/mutation/pit").get().asFile
        val roots = extensions.getByType<SourceSetContainer>().getByName("main")
        val sources = listOf(file("src/main/kotlin"), file("src/main/java"), rootProject.file("shared"))
        tasks.register<JavaExec>("pitMutation") {
            group = "verification"
            description = "Run the opt-in JVM core mutation pilot"
            dependsOn(tests)
            classpath(pit, tests.get().classpath)
            mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
            args(
                "--reportDir", report.absolutePath,
                "--sourceDirs", sources.joinToString(",") { it.absolutePath },
                "--targetClasses", "io.heapy.reflekt.*",
                "--targetTests", "io.heapy.reflekt.*Test",
                "--mutableCodePaths", roots.output.classesDirs.joinToString(",") { it.absolutePath },
                "--threads", "2",
                "--timestampedReports=false",
                "--outputFormats", "XML",
                "--mutators", "DEFAULTS",
            )
        }
    }
}
