// The JVM and independent portable publications share the same Maven identity.
extensions.configure<PublishingExtension> {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set("Reflekt ${project.name}")
            description.set("Compile-time Kotlin discovery and reflection using K2")
            url.set("https://heapy.github.io/reflekt/")
            licenses {
                license {
                    name.set("Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0")
                }
            }
            developers { developer { id.set("Heapy"); name.set("Heapy") } }
            scm {
                connection.set("scm:git:https://github.com/Heapy/reflekt.git")
                developerConnection.set("scm:git:ssh://git@github.com/Heapy/reflekt.git")
                url.set("https://github.com/Heapy/reflekt")
            }
        }
    }
}
