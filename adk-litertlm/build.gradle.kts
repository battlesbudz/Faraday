// Vendored from battlesbudz/adk-kotlin (fork of google/adk-kotlin) — see
// adk-vendor/VENDOR.md. Upstream, this module depends on the stock Maven
// artifact com.google.ai.edge.litertlm:litertlm-android:0.16.1. Faraday
// must never package that artifact: the app runs on the reviewed, patched
// SDK AAR built by CI (third_party/litert-lm-0.18.0), which carries the
// same com.google.ai.edge.litertlm classes, and two copies of one class
// cannot coexist in an APK. So this module compiles against that same
// reviewed AAR (compileOnly) and :app supplies it at runtime, exactly as
// it does for its own engine code.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Same contract as app/build.gradle.kts: a missing property fails loudly;
// the stock Maven artifact is not an acceptable substitute.
fun requiredStreamingProperty(name: String): String = providers.gradleProperty(name).orNull
    ?.takeIf { it.isNotBlank() }
    ?: throw GradleException("Missing -P$name. Build the reviewed SDK with scripts/streaming-sdk first.")
val litertLmBridgeAar = rootProject.file(requiredStreamingProperty("litertLmBridgeAar"))

android {
    namespace = "com.google.adk.litertlm"
    compileSdk = 35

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
        }
    }

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation(project(":adk-core"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    compileOnly(files(litertLmBridgeAar))
}
