import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

val buildState = rootProject.extra["mlibState"] as String
val versionParts = rootProject.version.toString().split(".").map(String::toInt)
require(versionParts.size == 3 && versionParts[0] in 0..2099 && versionParts[1] in 0..999 && versionParts[2] in 0..999) {
    "MLib version must be MAJOR.MINOR.PATCH with MINOR and PATCH below 1000"
}
val androidVersionCode = versionParts[0] * 1_000_000 + versionParts[1] * 1_000 + versionParts[2]
require(androidVersionCode > 0) { "MLib Android versionCode must be positive" }
val credentials =
    Properties().apply {
        val file = file("$buildState/telegram.env")
        if (file.exists()) file.inputStream().use { load(it) }
    }

fun credential(name: String) =
    (System.getenv(name) ?: credentials.getProperty(name, "")).trim().trim('"', '\'')

// Release signing material stays outside the checkout. When it is absent (for
// example in a read-only CI build job) Gradle emits unsigned release APKs that a
// separate, reviewed signing job signs and verifies.
val releaseSigningProperties = file("$buildState/signing.properties")
val releaseKeystore = file("$buildState/mlib-release.jks")
val hasReleaseSigning = releaseSigningProperties.isFile && releaseKeystore.isFile

// Native license texts are mandatory for release packaging. Debug/compile-only
// validation may opt out with -PmlibRequireNativeLicenses=false.
val requireNativeLicenses =
    providers.gradleProperty("mlibRequireNativeLicenses").map(String::toBoolean).orElse(true).get()
val nativeLicenseFiles =
    listOf(
        file("$buildState/tdlib-src/LICENSE_1_0.txt"),
        file("$buildState/native/openssl/LICENSE.txt"),
    )
val ossNoticeDirectory = layout.buildDirectory.dir("generated/ossNotice")
// A resolved runtime inventory is mandatory for release packaging. Debug/dev
// builds keep a placeholder notice when the graph cannot be resolved offline.
// Override explicitly with -PmlibRequireOssInventory=true|false.
val releaseTaskRequested =
    gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }
val requireOssInventory =
    providers.gradleProperty("mlibRequireOssInventory")
        .map(String::toBoolean)
        .orElse(releaseTaskRequested)
        .get()
val verifyNativeLicenses =
    tasks.register("verifyNativeLicenses") {
        // Always run: a missing native license must fail release packaging even
        // when the Copy output itself is up to date.
        doLast {
            if (requireNativeLicenses) {
                val missing = nativeLicenseFiles.filterNot { it.isFile }
                require(missing.isEmpty()) {
                    "Missing native license files required for release packaging: " +
                        missing.joinToString(", ") { it.absolutePath }
                }
            }
        }
    }
val generateOssNotice =
    tasks.register("generateOssNotice") {
        inputs.property("requireOssInventory", requireOssInventory)
        inputs.files(nativeLicenseFiles)
        outputs.dir(ossNoticeDirectory)
        // Always regenerate: a stale notice must never be reused for a release.
        outputs.upToDateWhen { false }
        doLast {
            val inventory =
                try {
                    configurations.getByName("releaseRuntimeClasspath")
                        .incoming.resolutionResult.allComponents
                        .mapNotNull { component ->
                            if (component.id is org.gradle.api.artifacts.component.ProjectComponentIdentifier) {
                                null
                            } else {
                                component.moduleVersion?.let { "${it.group}:${it.name}:${it.version}" }
                            }
                        }
                        .distinct()
                        .sorted()
                } catch (failure: Exception) {
                    if (requireOssInventory) {
                        throw org.gradle.api.GradleException(
                            "Could not resolve the release runtime dependency inventory required for release packaging.",
                            failure,
                        )
                    }
                    emptyList()
                }
            if (requireOssInventory && inventory.isEmpty()) {
                throw org.gradle.api.GradleException(
                    "The release runtime dependency inventory is empty; refusing to package a release OSS notice.",
                )
            }
            val output = ossNoticeDirectory.get().asFile.apply { mkdirs() }
            output.resolve("OSS-LICENSES.txt").writeText(
                buildString {
                    appendLine("MLib open-source software notices")
                    appendLine()
                    appendLine("MLib is distributed under the MIT License; see MLib-MIT.txt.")
                    appendLine()
                    appendLine("Native components:")
                    appendLine("- TDLib: Boost Software License 1.0; see Boost-1.0.txt.")
                    appendLine("- OpenSSL: Apache License 2.0; see Apache-2.0.txt.")
                    appendLine("- Fluent Emoji artwork: MIT; see Fluent-Emoji-MIT.txt.")
                    appendLine()
                    appendLine("Resolved runtime dependencies (group:name:version):")
                    if (inventory.isEmpty()) {
                        appendLine("- Dependency resolution was unavailable; see THIRD-PARTY.md.")
                    } else {
                        inventory.forEach { appendLine("- $it") }
                    }
                    appendLine()
                    appendLine("Full component versions and source links: THIRD-PARTY.md")
                },
            )
        }
    }
val licenseAssets =
    tasks.register<Copy>("prepareLicenseAssets") {
        dependsOn(verifyNativeLicenses, generateOssNotice)
        from(rootProject.file("LICENSE")) { rename { "MLib-MIT.txt" } }
        from(rootProject.file("shared/licenses/Fluent-Emoji-MIT.txt"))
        from(rootProject.file("docs/third-party.md")) { rename { "THIRD-PARTY.md" } }
        from(file("$buildState/tdlib-src/LICENSE_1_0.txt")) { rename { "Boost-1.0.txt" } }
        from(file("$buildState/native/openssl/LICENSE.txt")) { rename { "Apache-2.0.txt" } }
        from(ossNoticeDirectory)
        into(layout.buildDirectory.dir("generated/licenseAssets"))
    }

android {
    // Keep the inherited Kotlin source namespace for now; the install identity is
    // applicationId, which is deliberately unique to MLib.
    namespace = "app.spotygram"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "pt.ginjeira.mlib"
        minSdk = 26
        targetSdk = 36
        versionCode = androidVersionCode
        versionName = rootProject.version.toString()
        buildConfigField("int", "TELEGRAM_API_ID", credential("TELEGRAM_API_ID").ifBlank { "0" })
        buildConfigField("String", "TELEGRAM_API_HASH", "\"${credential("TELEGRAM_API_HASH")}\"")
        buildConfigField("boolean", "TELEGRAM_TEST_DC", "false")
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                val props = Properties()
                releaseSigningProperties.inputStream().use { props.load(it) }
                storeFile = releaseKeystore
                storePassword = props.getProperty("storePassword", "")
                keyAlias = props.getProperty("keyAlias", "mlib")
                keyPassword = props.getProperty("keyPassword", "")
            }
        }
    }
    buildTypes {
        debug {
            // Debug builds always use Android's debug signer. The production release key
            // must never be usable for an installable debug variant.
            applicationIdSuffix = ".dev"
            buildConfigField(
                "boolean",
                "TELEGRAM_TEST_DC",
                providers.gradleProperty("telegramTestDc").orElse("false").get(),
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }
    sourceSets["main"].jniLibs.directories += "$buildState/jniLibs"
    sourceSets["main"].java.srcDir(rootProject.file("shared/src/main/kotlin"))
    sourceSets["main"].res.srcDir(rootProject.file("shared/src/main/res"))
    sourceSets["main"].assets.directories += layout.buildDirectory.get().dir("generated/licenseAssets").asFile.path
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        jniLibs.useLegacyPackaging = false
        // Keep META-INF/{AL2.0,LGPL2.1}. Those files are license notices required
        // by Apache-2.0/LGPL dependencies and must remain in the APK.
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Robolectric's native graphics runtime keeps Bitmap/Canvas badge rendering
                // deterministic instead of falling back to legacy shadow bitmaps.
                test.systemProperty("robolectric.graphicsMode", "NATIVE")
            }
        }
    }
}

tasks.named("preBuild").configure { dependsOn(licenseAssets) }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.media3:media3-test-utils:1.8.0")
    testImplementation("androidx.media3:media3-test-utils-robolectric:1.8.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
