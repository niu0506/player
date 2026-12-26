# 影音盒

Android 本地音视频播放器：Kotlin + 单 Activity + `MediaSessionService`，Media3 / ExoPlayer 负责播放，Room 负责本地持久化；界面基于 Material 3，支持浅色 / 深色主题。

## 功能

- **媒体库**：扫描 MediaStore 视频与音频，按文件夹自然序分组；支持名称/时长/自定义排序、搜索与全部/视频/音频筛选。
- **播放**：后台与锁屏播放、按 URI 断点续播、顺序/列表循环/单曲循环/随机四种模式、7 档倍速、多音轨与内嵌字幕。
- **播放界面**：迷你栏、播放页、全屏、画中画共用同一个 `PlayerView`；全屏支持双击快进快退、横滑 seek、亮度/音量手势。
- **播放队列**：底部队列抽屉显示权威顺序，支持拖拽排序与 TalkBack 上移/下移；拖拽按 URI key 提交，列表扫描更新时不会移错条目。
- **媒体管理**：多选、左滑删除、操作抽屉；设备文件走系统删除确认，外部文件只移出播放列表，删除支持撤销。
- **外部文件**：`ACTION_VIEW` / `ACTION_SEND` 打开的文件可直接加入并播放；媒体库内已有文件在具备读取权限时直接引用原 URI，其他来源优先申请持久读权限，否则复制到应用私有目录，避免重启后失效。
- **更新**：GitHub Releases 检查更新，`DownloadManager` 下载，安装前校验包名、`versionName` 与 SHA-256；下载中/暂停时有状态提示。
- **设置**：主题、亮度跟随系统、重置本地数据和检查更新。

## 构建

要求 JDK 21 和 Android SDK（Gradle daemon toolchain 为 21，源码兼容级别为 Java 17）；SDK 路径写入 `local.properties` 的 `sdk.dir`。

```bash
./gradlew assembleDebug      # 调试包
./gradlew assembleRelease    # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew testDebugUnitTest  # JVM 单元测试
./gradlew lintDebug          # 静态检查
./gradlew ktlintCheck        # Kotlin 代码风格检查
./gradlew detekt             # Kotlin 静态分析（历史问题见 config/detekt/baseline.xml）
```

Kotlin 代码风格由 ktlint 检查，规则配置见 `.editorconfig`；与现有紧凑换行风格冲突的纯排版规则暂未启用。
detekt 在默认规则集上关闭了 `MagicNumber` 等少量风格规则，历史复杂度/异常处理问题记录在基线中。

签名信息优先读取环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次读取 `keystore.properties`。两者都缺失时本地构建跳过签名。

版本号与更新说明统一维护在 `version.json`，发布时更新并推送同名 `v<versionName>` tag。

## 技术栈

Kotlin、Media3 / ExoPlayer、Room、AndroidX、ViewBinding、Material 3、Kotlin Coroutines；单元测试使用 JUnit 4，代码风格检查使用 ktlint，静态分析使用 detekt。

## 项目结构

```
app/src/main/java/io/github/niu0506/player/
├── AppContainer.kt            # 应用级依赖容器：仓库与进程级协调器
├── PlayerApp.kt               # 应用入口：创建容器并做启动初始化
├── LibraryScanCoordinator.kt  # 应用级媒体库扫描与原子对账
├── model/
│   ├── MediaItemData.kt       # 播放列表条目模型
│   └── MediaKey.kt            # 媒体身份键与 URI 归一化
├── data/
│   ├── PlayerRepository.kt    # 数据层门面：组合各 store 与附属 KV 重试
│   ├── RepositoryCore.kt      # 持久化引擎：数据库生命周期、写代际与串行落盘
│   ├── PlaylistStore.kt       # 播放列表状态、排序与扫描对账
│   ├── PlaybackStateStore.kt  # 播放进度与上次播放项
│   ├── MissingRecordsStore.kt # 缺失记录与宽限期状态
│   ├── ScanReconcile.kt       # 扫描对账与清理判定纯函数
│   ├── MediaQuery.kt          # URI 定位、文件夹键与时间格式化
│   ├── RepositoryKeys.kt      # KV 键常量
│   ├── PlayerDatabase.kt      # Room 实体、DAO、数据库与显式迁移
│   ├── MediaStoreScanner.kt   # MediaStore 媒体扫描
│   ├── MediaPermissions.kt    # 媒体库读取权限判定
│   └── ExternalMediaStore.kt  # 外部文件持久授权与私有目录复制
├── domain/
│   ├── PlaybackPolicy.kt      # 进度、失败跳过与播放模式策略
│   ├── PlaylistPolicy.kt      # 列表/队列差分与删除判定
│   └── PlaylistOperations.kt  # 自然排序、顺序模式、增删改与增量落盘差异
├── playback/
│   ├── PlayerService.kt       # MediaSessionService：ExoPlayer、MediaSession、进度落盘
│   ├── PlaybackCoordinator.kt # 应用级播放协调
│   ├── ProgressCache.kt       # 进度差量落盘缓存
│   └── LibraryResetCoordinator.kt # 本地数据重置
├── update/
│   ├── UpdateManager.kt       # 更新检查、下载与安装
│   ├── UpdateChecker.kt       # GitHub Releases 版本检查
│   ├── UpdateStore.kt         # 下载登记与 APK 校验
│   └── PackageReplacedReceiver.kt # 升级后清理安装包
└── ui/
    ├── MainActivity.kt        # 入口 Activity：列表、服务连接、队列、删除、外部打开、权限
    ├── MainViewModel.kt       # 界面状态保存
    ├── common/
    │   ├── PlayerUi.kt        # 提示胶囊与通用 UI 计算
    │   ├── ModernSheets.kt    # 底部抽屉与对话框构建器
    │   ├── PlayerViews.kt     # 自定义 View：声纹、比例布局、拖拽把手
    │   ├── PrecisionSeekBar.kt # 精确进度条与无障碍动作
    │   ├── ChromeMetrics.kt   # 底部 chrome 尺寸与留白
    │   └── MediaThumbnails.kt # 视频缩略图缓存
    ├── library/
    │   └── LibraryAdapter.kt  # 媒体库列表适配器
    ├── nowplaying/
    │   ├── PlayerSurfaceController.kt # 单 PlayerView 宿主：迷你/舞台/全屏/PiP
    │   ├── GestureController.kt # 播放页手势控制
    │   └── QueueSheet.kt      # 队列抽屉与拖拽排序
    └── settings/
        └── ThemeController.kt # 主题偏好
```

## 核心机制

- 应用级依赖由 `AppContainer` 组合；`PlayerRepository` 作为数据门面，内部拆分 `RepositoryCore`（数据库生命周期、写代际与串行落盘）与播放列表、播放状态、缺失记录三个 store；Service 与界面通过同一实例共享权威状态。
- 扫描与本地数据重置分别由应用级 `LibraryScanCoordinator`、`LibraryResetCoordinator` 执行，不随 Activity 生命周期取消。
- 队列变化使用 `planQueueDiff` 计算最小 Add/Remove/Move/Replace 操作；当前项被删除导致整体重建时保留原后继，避免跳回第一首。
- 进度每 5 秒差量落盘，并在暂停、结束、换项、seek、回前台等时机补记。

## 已知限制

- 只扫描主外部存储卷，SD 卡 / OTG 媒体不会自动导入。
- 字幕仅支持视频内嵌轨道，不支持外部字幕文件。
- 音频不读取内嵌专辑封面。
- 宽屏平板双栏布局尚未单独适配。

## License

MIT，见 [LICENSE](LICENSE)。
