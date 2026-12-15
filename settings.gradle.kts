pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.name == "com.google.dagger.hilt.android") {
                useModule("com.google.dagger:hilt-android-gradle-plugin:${requested.version}")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "newBV"
include(":app")
include(":bili-api")
include(":bili-api-grpc")
include(":bili-subtitle")
include(":player")
include(":danmaku")
include(":danmaku-engine")
include(":core")
include(":data")
// Macrobenchmark + Baseline Profile 生成器：只在 CI 的 Gradle Managed Device 上跑，不进任何 APK
include(":benchmark")
