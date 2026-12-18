// Vendored from stixez/droid-mcp (Apache-2.0), adapted to Faraday's
// toolchain (AGP 8.7.3 / Kotlin 2.3.21 / compileSdk 35). See ../VENDOR.md.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.droidmcp.accessibility"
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
        checkDependencies = false
    }
}

dependencies {
    implementation(project(":vendor:droid-mcp:droid-mcp-core"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
