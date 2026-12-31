// 根构建脚本：声明插件版本，具体应用在 app 模块。
buildscript {
    dependencies {
        // AGP 9.5.3 内置 Kotlin 默认解析 KGP 2.2.10；显式引入最新稳定 KGP 以对齐编译器版本。
        classpath(libs.kotlin.gradle.plugin)
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
}
