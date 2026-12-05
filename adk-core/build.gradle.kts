// Vendored from battlesbudz/adk-kotlin (fork of google/adk-kotlin) — see
// adk-vendor/VENDOR.md for the pinned source commit and the source-set
// mapping. Upstream builds this module as a Kotlin Multiplatform library
// (AGP 9); Faraday's build (AGP 8.7.3, Gradle 8.10.2) compiles the same
// Android-variant sources as a plain Android library instead. Dependency
// versions below are the fork's own pins from its gradle/libs.versions.toml
// at the vendored commit.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21"
}

android {
    namespace = "com.google.adk"
    compileSdk = 35

    // The three vendored source sets keep their own directories: twelve
    // relative paths exist in two source sets each (an expect declaration
    // in one, its actual in the other), so merging them into one directory
    // would silently drop half of each pair. All three are registered as
    // the main source set's directories instead.
    sourceSets {
        getByName("main") {
            java.setSrcDirs(
                listOf(
                    "src/commonMain/java",
                    "src/commonJvmAndroidMain/java",
                    "src/androidMain/java",
                )
            )
        }
    }

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // The vendored sources are a Kotlin Multiplatform module's
            // Android variant: commonMain declares 27 expect declarations
            // whose actuals live in the commonJvmAndroidMain/androidMain
            // files vendored alongside. Compiling that union in one plain
            // Android library module needs the multiplatform flags the KMP
            // plugin would normally set.
            freeCompilerArgs.addAll("-Xmulti-platform", "-Xexpect-actual-classes")
        }
    }

    // The vendored code is upstream's, not Faraday's: its lint findings are
    // recorded as spike evidence, not allowed to fail Faraday's build.
    lint {
        abortOnError = false
    }
}

dependencies {
    // core/src/commonMain (fork core/build.gradle.kts, commonMain block)
    implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    api("com.google.genai:google-genai-kotlin:2.4.0")
    // compileOnly upstream: google-genai-kotlin brings ktor at runtime.
    compileOnly("io.ktor:ktor-http:3.4.3")
    // core/src/commonJvmAndroidMain
    implementation("net.sf.kxml:kxml2:2.3.0")
    implementation("org.yaml:snakeyaml:2.2")
    implementation("io.opentelemetry:opentelemetry-api:1.62.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactive:1.10.2")
    implementation("org.reactivestreams:reactive-streams:1.0.4")
    // core/src/androidMain
    implementation("com.google.auth:google-auth-library-oauth2-http:1.48.0")
    // Fork core/build.gradle.kts commonJvmAndroidMain: ktor client is an
    // implementation dependency there. Declaring it at the fork's 3.4.3
    // also lifts google-genai-kotlin's transitive ktor 3.0.3 to 3.4.3 by
    // newest-wins — the same resolution the fork's own build produces —
    // and keeps the compileOnly ktor-http 3.4.3 above consistent with the
    // runtime classpath (AGP consistent resolution made 3.0.3 strict when
    // these were missing; first spike build failed on exactly that).
    implementation("io.ktor:ktor-client-core:3.4.3")
    implementation("io.ktor:ktor-client-java:3.4.3")
    implementation("io.ktor:ktor-client-okhttp:3.4.3")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    implementation("androidx.appsearch:appsearch:1.1.0")
    implementation("androidx.appsearch:appsearch-local-storage:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")
    // compileOnly upstream, mirrored: consumers are not forced onto these.
    compileOnly("androidx.appfunctions:appfunctions:1.0.0-beta01")
    compileOnly("io.modelcontextprotocol:kotlin-sdk-client:0.15.0")
}
