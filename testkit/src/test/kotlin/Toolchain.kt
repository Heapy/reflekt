package testkit

internal fun isolatedEnvironment(home: String, environment: Map<String, String>): Map<String, String> =
    environment.toMutableMap().apply {
        remove("GRADLE_RO_DEP_CACHE")
        remove("GRADLE_OPTS")
        put("GRADLE_USER_HOME", home)
    }

private val block = Regex("""(?ms)^plugins \{\R(.*?)^}""")
private val external = Regex("""(?:kotlin\("[\w.-]+"\)|id\("org\.jetbrains\.dokka"\)) version "[\w.-]+"(?: apply false)?""")

/** Reuse the producer's version declarations without evaluating any project or applying its plugins. */
internal fun pluginRequests(script: String): String {
    val plugins = requireNotNull(block.find(script)) { "Missing top-level plugins block" }
    val requests = plugins.groupValues[1].lineSequence().map(String::trim)
        .filter { it.isNotEmpty() && it != "base" }
        .map {
            require(external.matches(it)) { "Unsupported toolchain declaration: $it" }
            "    " + it.removeSuffix(" apply false") + " apply false"
        }.toList()
    require(requests.isNotEmpty()) { "No external plugins to prepare" }
    return requests.joinToString("\n", "plugins {\n", "\n}\n")
}

internal fun isKotlinDownloadFailure(version: String, message: String): Boolean =
    listOf("jvm", "multiplatform").any {
        val plugin = "org.jetbrains.kotlin.$it"
        "could not resolve plugin artifact '$plugin:$plugin.gradle.plugin:$version'" in message
    }

private const val REPOSITORY = """https://(?:repo\.maven\.apache\.org/maven2|plugins\.gradle\.org/m2|""" +
    """maven-central\.storage-download\.googleapis\.com/maven2)/"""
private val transfer = Regex("""Could not (?:GET|HEAD) '$REPOSITORY[^']+'\.\s*(?:>\s*)?Received status code 429 from server:""")
private val response = Regex("Received status code")
private val httpError = Regex("HTTP [45][0-9][0-9]:")
private val markerLimit = Regex("HTTP 429: $REPOSITORY")
private val brokenProject = Regex("""(?m)^(?:e: |> Task .* FAILED|Execution failed for task |.*Script compilation error)""")

private fun retryable(version: String?, message: String): Boolean {
    if (brokenProject.containsMatchIn(message)) return false
    // A cached repository URL elsewhere in --info output is not evidence of a failed transfer.
    val transfers = response.findAll(message).count()
    val errors = httpError.findAll(message).count()
    if (transfers != transfer.findAll(message).count() || errors != markerLimit.findAll(message).count()) return false
    if (transfers > 0) return true
    if (errors > 0) return "could not resolve plugin artifact 'org.jetbrains." in message
    return version != null && isKotlinDownloadFailure(version, message)
}

internal fun resolveKotlinPlugins(version: String?, wait: (Int) -> Unit, resolve: (Int) -> Unit) {
    for (attempt in 1..3) {
        try {
            resolve(attempt)
            return
        } catch (failure: RuntimeException) {
            val message = failure.message.orEmpty()
            if (attempt == 3 || !retryable(version, message)) throw failure
            wait(attempt)
        }
    }
}
