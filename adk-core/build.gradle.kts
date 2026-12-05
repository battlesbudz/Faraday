// Vendored from battlesbudz/adk-kotlin (fork of google/adk-kotlin) — see
// adk-vendor/VENDOR.md for the pinned source commit and the source-set
// mapping. Upstream builds this module with Gradle 9 / AGP 9's
// com.android.kotlin.multiplatform.library plugin; Faraday's build
// (AGP 8.7.3, Gradle 8.10.2) cannot run that plugin, so this module uses
// the classic combination instead: org.jetbrains.kotlin.multiplatform +
// com.android.library with an androidTarget, and the fork's own source-set
// layout (commonMain / commonJvmAndroidMain / androidMain). The KMP plugin
// is not optional here: the sources pair 27 expect declarations in
// commonMain with actuals in the platform source sets, and Kotlin 2.x
// only pairs expect/actual across a real multiplatform source-set
// hierarchy — compiling the union in one plain module leaves every
// actual "without a corresponding expected declaration" (spike builds 1–3
// in the spike analysis ledger). Dependency versions below are the fork's
// own pins from its gradle/libs.versions.toml at the vendored commit,
// with scopes transcribed from the fork's core/build.gradle.kts.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.multiplatform")
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21"
}

android {
    namespace = "com.google.adk"
    compileSdk = 35

    defaultConfig {
        minSdk = 30
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The vendored code is upstream's, not Faraday's: its lint findings are
    // recorded as spike evidence, not allowed to fail Faraday's build.
    lint {
        abortOnError = false
    }
}

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains.kotlinx:atomicfu:0.33.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
            api("com.google.genai:google-genai-kotlin:2.4.0")
            // compileOnly upstream: google-genai-kotlin brings ktor at runtime.
            compileOnly("io.ktor:ktor-http:3.4.3")
        }

        val commonJvmAndroidMain by creating {
            dependsOn(commonMain.get())
            dependencies {
                // compileOnly here, implementation in the fork: kxml2's jar
                // bundles the org.xmlpull.v1 API classes, which Android's
                // framework also provides — as program classes they make R8
                // fail the app build outright ("Library class
                // android.content.res.XmlResourceParser implements program
                // class org.xmlpull.v1.XmlPullParser", spike build 7). The
                // only vendored caller of org.kxml2 classes is
                // FunctionToolExtensions.toPromptDescription (tool schemas
                // rendered as XML prompt text), which has no callers in the
                // vendored core/litertlm code — LiteRT-LM tool calling is
                // native, not prompt-text. So the spike compiles against
                // kxml2 without packaging it; a production adoption that
                // wants that utility should strip org/xmlpull/** from the
                // jar with an artifact transform instead.
                compileOnly("net.sf.kxml:kxml2:2.3.0")
                implementation("org.yaml:snakeyaml:2.2")
                implementation("io.opentelemetry:opentelemetry-api:1.62.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactive:1.10.2")
                implementation("org.reactivestreams:reactive-streams:1.0.4")
                implementation("io.ktor:ktor-client-core:3.4.3")
                implementation("io.ktor:ktor-client-java:3.4.3")
                implementation("io.ktor:ktor-client-okhttp:3.4.3")
            }
        }

        androidMain {
            dependsOn(commonJvmAndroidMain)
            dependencies {
                implementation("com.google.auth:google-auth-library-oauth2-http:1.48.0")
                implementation("androidx.room:room-runtime:2.8.4")
                implementation("androidx.room:room-ktx:2.8.4")
                // Fork pins appsearch 1.1.0, whose AAR metadata demands
                // compileSdk 36 + AGP 8.9.1 — it is built with AGP 9, and
                // :app:checkReleaseAarMetadata rejected it in the spike's
                // fifth build. 1.1.0-beta01 is the newest AppSearch this
                // toolchain accepts (its metadata: minCompileSdk 35, no
                // AGP floor; the 36/8.9.1 requirements landed in rc01) —
                // verified against the artifacts' own aar-metadata.properties
                // on Google's Maven repo. (There is no stable appsearch
                // 1.0.0; the line went 1.0.0-alpha04 → 1.1.0 alphas.)
                implementation("androidx.appsearch:appsearch:1.1.0-beta01")
                implementation("androidx.appsearch:appsearch-local-storage:1.1.0-beta01")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-guava:1.10.2")
                // compileOnly upstream, mirrored.
                compileOnly("androidx.appfunctions:appfunctions:1.0.0-beta01")
                compileOnly("io.modelcontextprotocol:kotlin-sdk-client:0.15.0")
            }
        }
    }
}
