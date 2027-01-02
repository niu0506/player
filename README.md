# 影音盒

Android 本地音视频播放器。Kotlin + 单 Activity + `MediaSessionService`，Media3 / ExoPlayer 播放，Room 持久化；界面基于 Material 3，支持浅色 / 深色主题。

## 功能

- **媒体库**：扫描 MediaStore 视频与音频，按文件夹自然序分组；支持搜索与全部 / 视频 / 音频筛选。
- **播放**：后台与锁屏播放、按 URI 断点续播、顺序 / 列表循环 / 单曲循环 / 随机四种模式、1x / 2x 两档倍速、多音轨与内嵌字幕。
- **播放界面**：迷你栏、播放页、全屏、画中画共用同一个 `PlayerView`；液态玻璃风格（悬浮迷你栏 / 悬浮底栏 / 播放页环境光 + 玻璃 Dock）；播放页为固定深色媒体 chrome；拖动进度条显示缩略图与时间预览；双击画面左右两侧快进 / 快退并按 5 秒步进连击累加（上限 20 秒，切歌或单击后重置）；支持横滑 seek、亮度 / 音量手势。
- **队列**：底部队列抽屉按当前顺序展示并高亮正在播放项，点击切换。
- **媒体管理**：多选、左滑删除、操作抽屉；设备文件走系统删除确认，外部文件只移出列表并可撤销。
- **外部文件**：`ACTION_VIEW` / `ACTION_SEND` 可直接加入播放；库内文件在具备读取权限时引用原 URI，其他来源优先申请持久读权限，否则复制到应用私有目录。
- **更新与设置**：GitHub Releases 检查更新，`DownloadManager` 下载，安装前校验包名、`versionName` 与 SHA-256；支持主题、亮度跟随系统、重置本地数据。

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

- ktlint 规则见 `.editorconfig`；detekt 配置与基线见 `config/detekt/`。
- 签名优先读环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次 `keystore.properties`；均缺失时本地跳过签名。
- 版本号与更新说明统一维护在 `version.json`，发布时更新并推送同名 `v<versionName>` tag。

## 项目结构

主源码只保留根核心包与 `ui` 两个包；依赖方向单向：`ui` → 根包协调器 / 仓库 / `MediaController`，`PlayerService` 只通过窄接口 `PlaybackHost` 反向暴露能力。

```text
app/
├── schemas/                                        # Room schema 基线（v1）
└── src/
    ├── main/java/io/github/niu0506/player/
    │   ├── PlayerApp.kt                            # 入口：AppContainer、扫描协调
    │   ├── PlayerDatabase.kt                       # Room v1 实体 / DAO / 数据库（唯一事实源）
    │   ├── MediaRepository.kt                      # 仓库：串行写、受管文件登记、playlistFlow 快照
    │   ├── MediaStore.kt                           # MediaStore 扫描、读取权限判定
    │   ├── ExternalMediaStore.kt                   # 外部打开授权、受管副本（原子发布 / 清理）
    │   ├── PlaylistOperations.kt                   # 列表纯逻辑：自然排序、增删改与恢复
    │   ├── PlaylistScanPolicy.kt                   # 扫描对账、缺失记录、进度合并（纯函数）
    │   ├── PlaylistPolicy.kt                       # MediaKey / 队列差分 / 列表判定规则
    │   ├── PlaybackPolicy.kt                       # 播放模式、倍速、进度、息屏策略
    │   ├── PlaybackCoordinator.kt                  # 播放协调、重置协调、进度缓存、错误跳过
    │   ├── PlaybackFocusController.kt              # 音频焦点自管
    │   ├── PlayerService.kt                        # MediaSessionService：ExoPlayer、队列同步、时长回填
    │   ├── QueueBinder.kt                          # 队列差分重建、断点恢复
    │   ├── SettingsStore.kt                        # Preferences DataStore 设置
    │   ├── ThemeController.kt                      # 启动主题偏好
    │   ├── LegacyStorageCleanup.kt                 # 旧版存储一次性清理
    │   ├── UpdateChecker.kt                        # 更新检查与校验纯函数
    │   ├── UpdateStore.kt                          # 下载登记与 APK 校验
    │   └── ui/
    │       ├── MainActivity.kt                     # 入口与外壳
    │       ├── MainActivityLibrary.kt              # 媒体库：筛选 / 搜索 / 多选 / 条目操作
    │       ├── MainActivityPlayback.kt             # 播放：渲染 / 控制器连接 / 队列抽屉 / 事件收集
    │       ├── MainActivityScan.kt                 # 扫描 / 外部打开 / 删除 / 重置
    │       ├── MainActivitySettings.kt             # 外壳装配 / 主题 / 设置 / 权限
    │       ├── MainViewModel.kt                    # LibraryUiState + SavedStateHandle
    │       ├── LibraryUiRenderer.kt                # 状态 → 列表 / 多选 / 外壳渲染
    │       ├── LibraryAdapter.kt                   # 列表适配器：分组 / 筛选 / 搜索 / 多选 / 进度
    │       ├── LibraryChromeController.kt          # 空态 / 骨架屏 / 扫描反馈
    │       ├── PlaybackUiController.kt             # 迷你栏 / 播放页 / 全屏渲染
    │       ├── PlayerSurfaceController.kt          # 唯一播放画面宿主（形态 / 全屏 / PiP）
    │       ├── PlayerSurfaceGeometry.kt            # 几何 / 变形动画 / 全屏 chrome / 轨道选择
    │       ├── GestureController.kt                # 播放器手势
    │       ├── PlayerUi.kt                         # 提示胶囊、PiP / 手势 / 进度辅助、均衡条
    │       ├── AudioSigilView.kt                   # 音频声纹自定义 View
    │       ├── RatioFrameLayout.kt                 # 固定宽高比容器
    │       ├── MediaThumbnails.kt                  # 视频行缩略图缓存
    │       ├── QueueSheet.kt                       # 播放队列底部抽屉
    │       ├── SeekPreviewController.kt            # 进度预览卡（缩略图 + 目标时间）
    │       ├── PrecisionSeekBar.kt                 # 精确进度条 + 左滑删除回调
    │       ├── ModernSheets.kt                     # 底部抽屉构建器、选项与确认框
    │       ├── ShapeBackgrounds.kt                 # 代码生成背景、ChromeMetrics、NavColors
    │       ├── DeletionCoordinator.kt              # 删除 / 撤销编排 + 文件删除调度
    │       ├── ExternalOpenCoordinator.kt          # 外部打开导入与待处理请求
    │       └── UpdateManager.kt                    # 更新提示 / 下载 / 安装交互
    ├── test/java/io/github/niu0506/player/         # JVM 单测（314 个用例）
    └── androidTest/java/io/github/niu0506/player/  # 仪器冒烟（冷启动）
```

数据流：UI 命令 → `MediaRepository`（串行事务写库并刷新快照）→ `playlistFlow` → UI 与 `PlayerService` 队列重建。

## 设计要点

- Room 单库 v1（`player_v2.db`，schema 基线在 `app/schemas`）是唯一事实源；写命令经仓库互斥串行提交，界面与 Service 只订阅 `playlistFlow` 快照。
- 外部副本登记在 `managed_file` 表，临时文件 + 原子 rename 发布，启动时清理孤儿文件；设置走 Preferences DataStore，仅主题保留同步 SharedPreferences。
- 不兼容旧版数据：首次启动由 `LegacyStorageCleanup` 清理旧库、旧偏好与旧副本目录。
- 扫描与本地数据重置在应用级协调器中执行，不随 Activity 生命周期取消；进度每 5 秒差量落盘，暂停 / 结束 / 换项 / seek 时补记。
- 自动备份与换机只保留主题偏好（`boot_theme`），数据库、导入副本、待删除队列与 DataStore 设置均被排除（见 `backup_rules.xml` 与 `data_extraction_rules.xml`）。

## 已知限制

- 只扫描主外部存储卷，SD 卡 / OTG 媒体不会自动导入。
- 字幕仅支持视频内嵌轨道，不支持外部字幕文件。
- 音频不读取内嵌专辑封面。
- 宽屏平板双栏布局尚未单独适配。

## License

MIT，见 [LICENSE](LICENSE)。
