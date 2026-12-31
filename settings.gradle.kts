// Gradle 设置：插件仓库与模块声明（依赖仓库配置在根 build.gradle.kts，避免使用 @Incubating API）。
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
rootProject.name = "Player"
include(":app")
