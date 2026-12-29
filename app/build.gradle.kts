import groovy.json.JsonSlurper
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.ksp)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

// version.json 是版本号与更新说明的唯一来源（CI 校验 tag / notes / versionName 一致）
val versionInfo = JsonSlurper().parseText(
    rootProject.file("version.json").readText()
) as Map<*, *>
val appVersionCode = (versionInfo["versionCode"] as? Number)?.toInt()
    ?: error("version.json 缺少有效的 versionCode")
val appVersionName = (versionInfo["versionName"] as? String)?.takeIf { it.isNotBlank() }
    ?: error("version.json 缺少有效的 versionName")
require(appVersionCode > 0) { "version.json 的 versionCode 必须大于 0" }

// 本地签名配置（keystore.properties 已被 .gitignore 忽略，CI 经环境变量注入）。
val keystoreProperties = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// 优先取环境变量，其次取本地 properties 文件。
fun envOrProp(envKey: String, propKey: String): String? =
    System.getenv(envKey) ?: keystoreProperties.getProperty(propKey)

android {
    namespace = "io.github.niu0506.player"

    compileSdk = 37
    defaultConfig {
        applicationId = "io.github.niu0506.player"
        minSdk = 24
        // 目标最新的稳定版本；compileSdk 37 亦满足 media3 1.11 的传递依赖要求
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // 仅本地验证：沙箱内 ~/.android 不可写时，用 workspace 内副本生成 debug 包。
        // 通过 -PdebugStore=<path> 传入；未传入时走 AGP 默认行为。
        val debugStore = providers.gradleProperty("debugStore").orNull
        if (debugStore != null) {
            create("debugLocal") {
                storeFile = file(debugStore)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        create("release") {
            // 签名信息优先级：环境变量 > keystore.properties
            storeFile = System.getenv("KEYSTORE_FILE")?.let { file(it) }
                ?: keystoreProperties.getProperty("storeFile")?.let { rootProject.file(it) }
            storePassword = envOrProp("KEYSTORE_PASSWORD", "storePassword")
            keyAlias = envOrProp("KEY_ALIAS", "keyAlias")
            keyPassword = envOrProp("KEY_PASSWORD", "keyPassword")
        }
    }

    buildTypes {
        if (providers.gradleProperty("debugStore").orNull != null) {
            getByName("debug") { signingConfig = signingConfigs.getByName("debugLocal") }
        }
        release {
            // 开启混淆与资源压缩
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("release")

            // 无签名信息时回退为无签名构建（*-unsigned.apk），不使构建失败
            if (signingConfigs.getByName("release").storeFile == null) {
                signingConfig = null
            }
        }
        create("staging") {
            // 与 release 相同的 R8 混淆 / 资源压缩，仅改用 debug 签名，
            // 用于在模拟器上验证混淆后的包仍能启动并跑通冒烟测试。
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName(
                if (providers.gradleProperty("debugStore").orNull != null) "debugLocal" else "debug"
            )
            applicationIdSuffix = ".staging"
        }
    }
    buildFeatures { viewBinding = true }
    sourceSets {
        // 导出的 Room schema 作为 androidTest assets 打包，MigrationTestHelper 依赖它校验迁移结果
        getByName("androidTest").assets.srcDirs("$projectDir/schemas")
    }
    testOptions {
        // 单元测试中未实现的 Android API 返回默认值而非抛异常
        unitTests.isReturnDefaultValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Room schema 是迁移的审计基线，必须随源码保存；禁止用破坏性迁移掩盖漏写 Migration。
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

ktlint {
    version.set(libs.versions.ktlint.engine.get())
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom("$rootDir/config/detekt/detekt.yml")
    baseline = file("$rootDir/config/detekt/baseline.xml")
}

dependencies {
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.appcompat)
    implementation(libs.recyclerview)
    implementation(libs.activity.ktx)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.viewmodel.savedstate)
    implementation(libs.material)
    implementation(libs.coroutines.android)
    // 显式抬到 1.8.1：room-testing 2.8.5 的迁移代码按 1.8.1 生成，
    // 而 lifecycle-viewmodel-savedstate 传递带入 1.7.3，锁文件会把 androidTest 运行时拉回旧版。
    implementation(libs.kotlinx.serialization.core)
    testImplementation(libs.junit)
    testImplementation(libs.json)

    implementation(libs.room.runtime)
    ksp(libs.room.compiler)

    androidTestImplementation(libs.test.ext.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.rules)
    androidTestImplementation(libs.test.core)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.room.testing)
}
