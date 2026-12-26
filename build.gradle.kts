// 根构建脚本：声明插件版本，具体应用在 app 模块。
buildscript {
    dependencies {
        // AGP 9.5.3 内置 Kotlin 默认解析 KGP 2.2.10；显式引入最新稳定 KGP 以对齐编译器版本。
        classpath(libs.kotlin.gradle.plugin)
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.detekt) apply false
}

// 锁定所有可解析配置的精确依赖版本，避免传递依赖漂移导致构建不可复现。
allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
}
