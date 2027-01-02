pluginManagement {
    // Kotlin 2.3 requires R8 >= 8.13.19; override AGP 8.7's older bundled shrinker.
    buildscript {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools:r8:8.13.19") }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "JarvisOSV2"
include(":app")
include(":phoneinference")
include(":pendant")
project(":pendant").projectDir = file("pendant/android")
include(":webshell")
// Vendored droid-mcp SDK modules (Apache-2.0) as recipe executor primitives;
// see vendor/droid-mcp/VENDOR.md. Main-screen first, operated display later.
include(":vendor:droid-mcp:droid-mcp-core")
include(":vendor:droid-mcp:droid-mcp-accessibility")
include(":vendor:droid-mcp:droid-mcp-flashlight")
include(":vendor:droid-mcp:droid-mcp-settings")
include(":vendor:droid-mcp:droid-mcp-playback")
include(":vendor:droid-mcp:droid-mcp-clipboard")
include(":vendor:droid-mcp:droid-mcp-alarms")
include(":vendor:droid-mcp:droid-mcp-apps")
include(":vendor:droid-mcp:droid-mcp-intent")
include(":vendor:droid-mcp:droid-mcp-notification-listener")
