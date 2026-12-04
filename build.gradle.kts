plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21" apply false
    id("com.google.dagger.hilt.android") version "2.57.1" apply false
    id("com.google.devtools.ksp") version "2.3.12" apply false
}

/**
 * Repository-owned CI entry point. Unlike GitHub Actions, this task runs on the
 * developer's machine and emits a durable JSON report for each local execution.
 */
tasks.register<Exec>("internalCi") {
    group = "verification"
    description = "Run NewGPT's independent local CI pipeline and persist its report."
    workingDir = rootDir
    val python = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
    commandLine(python, "tools/internal-ci/runner.py")
}

tasks.register<Exec>("internalCiDeploy") {
    group = "verification"
    description = "Run internal CI and explicitly install the passing debug build on a connected device."
    workingDir = rootDir
    val python = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "python" else "python3"
    commandLine(python, "tools/internal-ci/runner.py", "--deploy-device")
}
