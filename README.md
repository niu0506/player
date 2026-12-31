# 影音盒

Android 本地音视频播放器：Kotlin + 单 Activity + `MediaSessionService`，Media3 / ExoPlayer 播放，Room 持久化；界面基于 Material 3，支持浅色 / 深色主题。

## 功能

- **媒体库**：扫描 MediaStore 视频与音频，按文件夹自然序分组；支持搜索与全部 / 视频 / 音频筛选。
- **播放**：后台与锁屏播放、按 URI 断点续播、顺序 / 列表循环 / 单曲循环 / 随机四种模式、1x / 2x 两档倍速、多音轨与内嵌字幕。
- **播放界面**：迷你栏、播放页、全屏、画中画共用同一个 `PlayerView`；全屏支持双击快进快退、横滑 seek、亮度 / 音量手势。
- **播放队列**：底部队列抽屉显示当前权威顺序并高亮正在播放项，点击条目即可切换播放。
- **媒体管理**：多选、左滑删除、操作抽屉；设备文件走系统删除确认，外部文件只移出播放列表，删除支持撤销。
- **外部文件**：`ACTION_VIEW` / `ACTION_SEND` 打开的文件可直接加入播放；库内已有文件在具备读取权限时引用原 URI，其他来源优先申请持久读权限，否则复制到应用私有目录。
- **更新**：GitHub Releases 检查更新，`DownloadManager` 下载，安装前校验包名、`versionName` 与 SHA-256。
- **设置**：主题、亮度跟随系统、重置本地数据、检查更新。

## 构建

要求 JDK 21 与 Android SDK（`compileSdk` / `targetSdk` 37，`minSdk` 30，源码兼容 Java 17）；SDK 路径写入 `local.properties` 的 `sdk.dir`。

```bash
./gradlew assembleDebug             # 调试包
./gradlew assembleRelease           # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew assembleStaging           # 同 release 混淆 / 资源压缩的预发布包（debug 签名，包名 .staging）
./gradlew testDebugUnitTest         # JVM 单元测试
./gradlew connectedDebugAndroidTest # 模拟器 / 真机：冷启动冒烟
./gradlew lintDebug                 # 静态检查
./gradlew ktlintCheck               # Kotlin 代码风格检查
./gradlew detekt                    # Kotlin 静态分析
```

- ktlint 规则见 `.editorconfig`（与紧凑换行冲突的纯排版规则暂未启用）；detekt 配置与历史基线见 `config/detekt/`。
- 签名优先读环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次 `keystore.properties`；均缺失时本地跳过签名。
- 版本号与更新说明统一维护在 `version.json`，发布时更新并推送同名 `v<versionName>` tag。

## 技术栈

Kotlin、Media3 / ExoPlayer、Room、AndroidX、ViewBinding、Material 3、Kotlin Coroutines；JUnit 4、AndroidX Test、ktlint、detekt。

## 项目结构

约束：`app/src` 下每个 Kotlin 文件不超过 500 行；主源码只保留根核心包与 `ui` 两个包。

```
app/src/main/java/io/github/niu0506/player/
├── PlayerApp.kt               # 入口、依赖容器 AppContainer、媒体库扫描协调
├── MediaStore.kt              # MediaStore 扫描、读取权限、外部文件授权与私有副本
├── RepositoryCore.kt          # Room 实体 / DAO / 数据库、持久化引擎、KV 键
├── PlayerRepository.kt        # 数据层门面：播放列表 / 进度 / 缺失记录 store
├── PlaylistStore.kt           # 播放列表状态、排序与扫描对账
├── PlaylistOperations.kt      # 列表纯逻辑：自然排序、增删改与落盘差分
├── PlaylistPolicy.kt          # MediaKey / MediaItemData、队列差分与列表判定规则
├── PlaybackPolicy.kt          # 播放模式、倍速、进度与息屏策略
├── PlaybackCoordinator.kt     # 播放协调、重置协调、进度缓存与跳过策略
├── PlaybackFocusController.kt # 音频焦点自管理
├── PlayerService.kt           # MediaSessionService 播放服务
├── QueueBinder.kt             # 播放队列绑定、差分重建与断点恢复
├── UpdateManager.kt           # 检查 / 下载 / 校验 / 安装更新
├── UpdateStore.kt             # 下载登记与 APK 校验
└── ui/
    ├── MainActivity.kt               # 入口与外壳
    ├── MainActivityLibrary.kt        # 媒体库扩展 + MainViewModel / ThemeController / AppTab
    ├── MainActivityPlayback.kt       # 播放扩展与队列抽屉入口
    ├── MainActivityScan.kt           # 扫描 / 外部打开 / 删除 / 重置扩展
    ├── MainActivitySettings.kt       # 主题 / 设置 / 外壳装配 / 权限
    ├── PlayerUi.kt                   # 提示胶囊、PiP/手势/进度辅助、均衡条动画
    ├── ShapeBackgrounds.kt           # 代码生成背景、ChromeMetrics、NavColors
    ├── ModernSheets.kt               # 底部抽屉构建器、选项与确认框
    ├── PlayerViews.kt                # 自定义 View（声纹、比例容器、缩略图）+ 队列抽屉
    ├── PrecisionSeekBar.kt           # 精确进度条 + 左滑删除回调
    ├── PlayerSurfaceController.kt    # 唯一播放画面宿主
    ├── PlayerSurfaceGeometry.kt      # 画面几何 / 变形动画 / 全屏 chrome + 轨道选择
    ├── GestureController.kt          # 播放器手势
    ├── PlaybackUiController.kt       # 迷你栏 / 播放页 / 全屏渲染
    ├── LibraryAdapter.kt             # 媒体库列表适配器
    ├── LibraryChromeController.kt    # 列表空态 / 骨架屏与扫描反馈
    ├── DeletionCoordinator.kt        # 删除 / 撤销编排 + 文件删除调度
    └── ExternalOpenCoordinator.kt    # 外部打开导入与待处理请求
```

## 核心机制

- 依赖由 `AppContainer` 组合；`PlayerRepository` 作为数据门面，内部拆分 `RepositoryCore`（数据库生命周期、写代际与串行落盘）与播放列表、播放状态、缺失记录三个 store；Service 与界面共享同一权威状态。
- 扫描与本地数据重置由应用级协调器执行，不随 Activity 生命周期取消。
- 队列变化使用 `planQueueDiff` 计算最小操作；当前项被删除导致整体重建时保留原后继，避免跳回第一首。
- 进度每 5 秒差量落盘，并在暂停、结束、换项、seek、回前台等时机补记。
- 自动备份与换机只保留主题、亮度偏好；数据库、外部导入副本、待删除临时队列与更新下载登记均被排除（见 `backup_rules.xml` 与 `data_extraction_rules.xml`）。

## 已知限制

- 只扫描主外部存储卷，SD 卡 / OTG 媒体不会自动导入。
- 字幕仅支持视频内嵌轨道，不支持外部字幕文件。
- 音频不读取内嵌专辑封面。
- 宽屏平板双栏布局尚未单独适配。

## License

MIT，见 [LICENSE](LICENSE)。
