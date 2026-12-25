// 根构建脚本：仅声明插件版本，具体应用在 app 模块。
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.ksp) apply false
}

// 锁定所有可解析配置的精确依赖版本，避免传递依赖漂移导致构建不可复现。
allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
}
