pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
plugins { id("com.android.settings") version "9.1.1" }

android {
    execution {
        profiles {
            create("ciOptimized") {
                r8 {
                    runInSeparateProcess = true
                    jvmOptions += listOf("-Xmx5g", "-XX:ActiveProcessorCount=1", "-XX:+ExitOnOutOfMemoryError")
                }
            }
            create("lowMemory") {
                r8 {
                    runInSeparateProcess = true
                    val heapMb = providers.gradleProperty("NUVORA_R8_HEAP_MB").orNull
                        ?.toIntOrNull()?.takeIf { it in 1536..4096 } ?: 1536
                    jvmOptions += listOf("-Xmx${heapMb}m", "-XX:ActiveProcessorCount=2")
                    if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_25)) {
                        jvmOptions += "-XX:+UseCompactObjectHeaders"
                    }
                }
            }
        }
        defaultProfile = "lowMemory"
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("providers/cloudstream/m2"); content { includeGroup("com.lagradost.api") } }
        maven("https://jitpack.io") {
            content { includeGroup("com.github.Blatzar"); includeGroup("com.github.teamnewpipe"); includeGroup("com.github.TeamNewPipe") }
        }
    }
}
rootProject.name = "Nuvora-Kotlin"
include(":app")
include(":provider-engine")
project(":provider-engine").projectDir = file("providers/cloudstream")

include(":native-player")
project(":native-player").projectDir = file("player/vlc")

include(":javascript-runtime")
project(":javascript-runtime").projectDir = file("extensions/javascript")
