@file:Suppress("UnstableApiUsage")

import com.android.build.api.variant.HasUnitTestBuilder
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.google.ksp)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    // Baseline Profile 生成（CI 托管设备上录，见 :benchmark 模块）。
    // 它在 app 里自动创建 nonMinifiedRelease / benchmarkRelease 两个变体，下面 androidComponents 里把 preview 一侧的同名变体关掉
    alias(libs.plugins.androidx.baselineprofile)
}

// -PcomposeCompilerReports=true 时输出 Compose 稳定性 / 重组报告到 build/compose-reports（CI 存档，见 ci.yml）。
// 不能放进 buildSrc：那会把 KGP 带到根工程的 buildscript classpath 上，和 plugins 块的版本声明冲突
if ((findProperty("composeCompilerReports") as String?)?.equals("true", ignoreCase = true) == true) {
    val reportsDir =
        layout.buildDirectory
            .dir("compose-reports")
            .get()
            .asFile
    kotlin {
        compilerOptions {
            freeCompilerArgs.addAll(
                "-P",
                "plugin:androidx.compose.compiler.plugins.kotlin:reportsDestination=$reportsDir",
                "-P",
                "plugin:androidx.compose.compiler.plugins.kotlin:metricsDestination=$reportsDir",
            )
        }
    }
}

val localProperties = Properties()
localProperties.apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val signingPropertiesFile = rootProject.file("signing.properties")
val signingProperties = Properties()
if (signingPropertiesFile.exists()) {
    signingPropertiesFile.inputStream().use { signingProperties.load(it) }
}

android {
    namespace = AppConfiguration.appId
    compileSdk = AppConfiguration.compileSdk

    signingConfigs {
        if (signingPropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(signingProperties.getProperty("releaseStoreFile"))
                storePassword = signingProperties.getProperty("releaseStorePassword")
                keyAlias = signingProperties.getProperty("releaseKeyAlias")
                keyPassword = signingProperties.getProperty("releaseKeyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = AppConfiguration.applicationId
        minSdk = AppConfiguration.minSdk
        targetSdk = AppConfiguration.targetSdk
        versionCode = AppConfiguration.versionCode
        versionName = AppConfiguration.versionName

        testInstrumentationRunner = "dev.frost819.newbv.app.CustomTestRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField(
            "String",
            "CRASH_REPORT_TOKEN",
            "\"${localProperties.getProperty("crashReport.token", "")}\"",
        )

        // 桌面名称；测试包换成一眼能认出来的名字，免得和正式包分不清
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (signingPropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appLabel"] = "new BV Dev"
        }
        // 真机测试用：混淆、资源压缩与 release 完全一致，只是签 debug 签名、装在 debug 的包名上。
        // release 的签名密钥只在 CI 上，本地产出的包装不了；拿 debug 包去测的又是没经过 R8 的另一份代码
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("debug")
            versionNameSuffix = "-preview"
            manifestPlaceholders["appLabel"] = "new BV Dev"
            // 依赖的库模块没有 preview 构建类型，取它们的 release（同样是优化过的）
            matchingFallbacks += listOf("release")
        }
    }

    androidComponents {
        // 单元测试和插桩测试跑的都是没经过 R8 的 class，结果与 debug / release 的相同，不必再跑一遍
        beforeVariants(selector().withBuildType("preview")) { variantBuilder ->
            // enableUnitTest 在 VariantBuilder 和 HasUnitTestBuilder 上各声明了一次，直接访问会被判为歧义
            (variantBuilder as HasUnitTestBuilder).enableUnitTest = false
            variantBuilder.enableAndroidTest = false
        }
        // baselineprofile 插件给每个非 debug 构建类型都配了 nonMinified* / benchmark* 两个合成变体，
        // preview 是真机验证用的，没必要再为它录 profile、编两份 APK
        beforeVariants(selector().withBuildType("nonMinifiedPreview")) { it.enable = false }
        beforeVariants(selector().withBuildType("benchmarkPreview")) { it.enable = false }
        onVariants { variant ->
            variant.outputs.forEach { output ->
                if (output is com.android.build.api.variant.impl.VariantOutputImpl) {
                    output.outputFileName.set(
                        "newBV_${AppConfiguration.versionCode}_${AppConfiguration.versionName}_${variant.name}.apk",
                    )
                }
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            // Protobuf source files and desktop-only Jansi natives are not used at runtime on Android.
            excludes +=
                listOf(
                    "**/*.proto",
                    "/META-INF/native-image/jansi/**",
                    "/org/fusesource/jansi/internal/native/**",
                )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

baselineProfile {
    // 录 profile 的模块是 :benchmark；不写这行 generateReleaseBaselineProfile 只会合并已有的 profile，不会起模拟器去录
    from(project(":benchmark"))
    // 录好的 profile 写回源码目录随仓库走（CI 的 baseline-profile.yml 重新生成后提 PR），
    // 发版构建不现场录制——那要模拟器，release.yml 的任务里没有
    saveInSrc = true
    automaticGenerationDuringBuild = false
    // 只给 release 录：preview 是真机验证用的同源变体，debug 没经过 R8，录了也没意义
    filter { include("release") }
}

dependencies {
    // === Project modules ===
    implementation(project(":bili-api"))
    implementation(project(":bili-subtitle"))
    implementation(project(":player"))
    implementation(project(":danmaku"))
    implementation(project(":core"))
    implementation(project(":data"))

    // === AndroidX Core ===
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.material)

    // === Lifecycle ===
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    // === Navigation ===
    implementation(libs.androidx.navigation.compose)

    // === DataStore ===
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.datastore.preferences)

    // === Room ===
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // === Baseline Profile ===
    // 把 APK 里的 baseline.prof（由 app/src/main/baseline-prof.txt 编译而来）装进 ART 的参考剖面：
    // Android 12+ 安装时就按它编译，Android 9–11 及更早要等它写入后再由系统后台编译。
    // 此前只是经 Compose 间接带入，显式声明，免得上游调整依赖后悄悄丢掉。
    implementation(libs.androidx.profileinstaller)

    // === Compose ===
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.compose.tv.foundation)
    implementation(libs.androidx.compose.tv.material)
    debugImplementation(platform(libs.androidx.compose.bom))
    debugImplementation(libs.androidx.compose.ui.tooling)

    // === Hilt ===
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    // === Media3 ===
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.exoplayer.hls)

    // === Image loading (Coil 3) ===
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // === Networking ===
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.client.encoding)
    implementation(libs.ktor.client.serialization.kotlinx)
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(libs.okhttp)
    implementation(libs.okio)
    // 差量更新：bspatch 的 bzip2 解压（见 network/Bspatch.kt）
    implementation(libs.commons.compress)

    // === Kotlin ===
    implementation(libs.kotlinx.coroutines)
    implementation(libs.kotlinx.serialization)

    // === Other ===
    implementation(project(":danmaku-engine"))
    implementation(libs.androidsvg)
    implementation(libs.qrcode)
    debugImplementation(libs.leakcanary)

    // === Testing ===
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.truth)
    // mockk 把 JUnit Jupiter 带成编译期依赖：插桩测试用 JUnit4 runner，设备上用不到它，
    // 多份 META-INF/LICENSE.md 还会让测试 APK 的资源合并失败
    androidTestImplementation(libs.mockk.android) {
        exclude(group = "org.junit.jupiter")
    }
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
