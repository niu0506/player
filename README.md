# 影音盒

Android 本地音视频播放器。Kotlin + 单 Activity + `MediaSessionService`，Media3 / ExoPlayer 播放，Room 持久化，Material 3 浅色 / 深色主题。

## 功能

- **媒体库**：扫描 MediaStore 视频与音频（仅主外部存储卷，新增条目时长需 ≥ 5 秒，排除铃声 / 通知 / 闹钟 / 录音），按文件夹自然序分组；支持搜索（200ms 防抖）、全部 / 视频 / 音频筛选、多选与全选。
- **播放**：后台与锁屏播放；按 URI 断点续播（进度保留 90 天，完成阈值取 5 秒与 10% 时长较小者）；顺序 / 列表循环 / 单曲循环 / 随机四种模式；1x / 2x 倍速；多音轨与内嵌字幕切换；播放失败自动跳过下一项。
- **播放界面**：迷你栏、播放页、全屏、画中画共用同一个 `PlayerView`；液态玻璃风格；拖动进度条时视频显示缩略图预览；双击画面左 / 中 / 右三区分别快退 15 秒 / 暂停或播放 / 快进 15 秒；横滑 seek、左右半屏竖滑调亮度 / 音量；全屏控制栏播放中 3 秒自动收起，顶栏显示时钟与电量。
- **队列**：播放页「接下来播放」行是队列唯一入口；底部抽屉按当前顺序展示并高亮正在播放项，点击切换。
- **媒体管理**：设备文件经系统删除确认（批量按 200 条分片），外部来源只移出列表并可在提示窗内撤销；`ACTION_VIEW` / `ACTION_SEND` 可直接加入播放，可保留持久读权限时引用原 URI，否则复制到应用私有目录。
- **更新与设置**：GitHub Releases 检查更新，`DownloadManager` 下载，安装前校验 SHA-256、包名与 `versionName`；设置项含主题（跟随系统 / 浅色 / 深色）、亮度（手动 / 跟随系统）、重置本地数据、检查更新。

## 构建

要求 JDK 21 与 Android SDK（`compileSdk` / `targetSdk` 37，`minSdk` 30，Java 17）；SDK 路径写入 `local.properties` 的 `sdk.dir`。项目使用 Gradle Wrapper（9.9.4）、AGP 9.5.3、Kotlin 2.5.0。

```bash
./gradlew assembleDebug             # 调试包
./gradlew assembleRelease           # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew assembleStaging           # 同 release 混淆 / 资源压缩的预发布包（debug 签名，包名 .staging）
./gradlew testDebugUnitTest         # JVM 单元测试
./gradlew connectedDebugAndroidTest # 模拟器 / 真机：冷启动冒烟
./gradlew lintDebug                 # Android Lint
./gradlew ktlintCheck               # 代码风格检查
./gradlew detekt                    # Kotlin 静态分析
```

- 代码风格规则见 `.editorconfig`；detekt 配置与基线见 `config/detekt/`。
- 签名优先读环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次 `keystore.properties`；均缺失时回退为未签名构建。
- 版本号与更新说明唯一维护在 `version.json`，发布时更新并推送同名 `v<versionName>` tag。CI（`.github/workflows/build.yml`）在 PR、`v*` tag 与手动触发时运行单测、Lint、ktlint、detekt、release 构建与 API 35 模拟器冒烟；tag 构建再经独立 job 签名并创建 GitHub Release，需配置 `KEYSTORE_BASE64` 等 secrets。

## 项目结构

```text
app/
├── schemas/                                        # Room schema 基线（v1，5 张表）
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
    │   ├── UpdateChecker.kt                        # 更新检查、校验和工具、升级清理接收器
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
    ├── test/java/io/github/niu0506/player/         # JVM 单测（12 个文件，313 个用例）
    └── androidTest/java/io/github/niu0506/player/  # 仪器冒烟（冷启动 + 页面切换）
```

依赖方向单向：`ui` → 根包协调器 / 仓库 / `MediaController`；`PlayerService` 仅通过 `PlaybackHost` 反向暴露能力。数据流：UI 命令 → `MediaRepository`（串行事务写库并刷新内存快照）→ `playlistFlow` → UI 与播放队列差分重建（`QueueBinder`）。

## License

MIT，见 [LICENSE](LICENSE)。
