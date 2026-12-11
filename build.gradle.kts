plugins {
    id("com.android.application") version "9.1.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.4.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
    id("org.jetbrains.compose") version "1.12.0" apply false
}

version = "0.1.64"

// Supply-chain baseline for Dependency-Track/SBOM work (DEP-01):
// - Dependency locking is enabled for every configuration. The app, desktop and
//   server lockfiles are generated with
//   `./gradlew :app:dependencies :server:dependencies :desktop:dependencies --write-locks`
//   and committed. CI fails if the committed locks drift.
// - Gradle verification metadata is generated with
//   `./gradlew --write-verification-metadata sha256 help` and committed as
//   gradle/verification-metadata.xml. Android AAPT2/R8 tooling entries were
//   added from the pinned AGP versions; the remaining Android tooling graph is
//   exercised with the SDK in CI.
allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
}

subprojects {
    plugins.withId("org.jetbrains.kotlin.plugin.compose") {
        listOf(
            "org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.10.0",
            "io.coil-kt.coil3:coil-compose:3.3.0",
            "io.coil-kt.coil3:coil-network-okhttp:3.3.0",
            "dev.chrisbanes.haze:haze:2.0.1",
            "dev.chrisbanes.haze:haze-glass:2.0.1",
            "com.google.zxing:core:3.5.4",
            "com.googlecode.libphonenumber:libphonenumber:9.0.41",
        ).forEach { dependencies.add("implementation", it) }
    }
}

val buildState = file(providers.environmentVariable("MLIB_STATE")
    .orElse("${System.getProperty("user.home")}/.local/state/mlib").get()).canonicalFile
require(!buildState.toPath().startsWith(rootDir.canonicalFile.toPath())) {
    "MLIB_STATE must be outside the source checkout"
}
extra["mlibState"] = buildState.absolutePath
layout.buildDirectory.set(buildState.resolve("build/root"))
subprojects { layout.buildDirectory.set(buildState.resolve("build/$name")) }
