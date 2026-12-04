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
    commandLine("python3", "tools/internal-ci/runner.py")
}
