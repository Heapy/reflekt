plugins {
    application
}

repositories { mavenCentral() }

dependencies {
    implementation("org.ow2.asm:asm-util:9.9.1")
    implementation("org.ow2.asm:asm-analysis:9.9.1")
    implementation("org.ow2.asm:asm-tree:9.9.1")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
}

tasks.test { useJUnitPlatform() }
java { toolchain.languageVersion.set(JavaLanguageVersion.of(17)) }
application { mainClass = "io.heapy.reflekt.check.Audit" }
