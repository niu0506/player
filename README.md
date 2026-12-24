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

要求 JDK 17+ 和 Android SDK；SDK 路径写入 `local.properties` 的 `sdk.dir`。

```bash
./gradlew assembleDebug      # 调试包
./gradlew assembleRelease    # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew testDebugUnitTest  # JVM 单元测试
./gradlew lintDebug          # 静态检查
```

签名信息优先读取环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次读取 `keystore.properties`。两者都缺失时本地构建跳过签名。

版本号与更新说明统一维护在 `version.json`，发布时更新并推送同名 `v<versionName>` tag。

## 技术栈

Kotlin、Media3 / ExoPlayer、Room、AndroidX、ViewBinding、Material 3、Kotlin Coroutines；单元测试使用 JUnit 4。

## 项目结构

```
app/src/main/java/io/github/niu0506/player/
├── MainActivity.kt            # 入口 Activity：列表、服务连接、队列、删除、外部打开、权限
├── PlayerService.kt           # MediaSessionService：ExoPlayer、MediaSession、进度落盘
├── PlayerRepository.kt        # 数据层：播放列表、扫描、排序、Room、缺失记录
├── PlayerSurfaceController.kt # 单 PlayerView 宿主：迷你/舞台/全屏/PiP
├── PlayerUi.kt                # 手势、提示胶囊与通用 UI 计算
├── QueueSheet.kt              # 队列抽屉与拖拽排序
├── PlaylistPolicy.kt          # 列表/队列差分与删除判定
├── PlaybackPolicy.kt          # 播放进度、失败跳过与播放模式策略
├── ExternalMediaStore.kt      # 外部文件持久授权与私有目录复制
├── UpdateManager.kt           # 更新检查、下载与安装
├── UpdateStore.kt             # 更新下载登记与 APK 校验
├── PlaybackCoordinator.kt     # 应用级播放协调与本地数据重置
├── LibraryScanCoordinator.kt  # 应用级媒体库扫描
├── LibraryAdapter.kt          # 媒体库列表适配器
├── ModernSheets.kt            # 底部抽屉与对话框构建器
├── PlayerViews.kt             # 自定义 View：声纹、比例布局、拖拽把手
├── PrecisionSeekBar.kt        # 精确进度条与无障碍动作
├── ThemeController.kt         # 主题偏好
├── ChromeMetrics.kt           # 底部 chrome 尺寸与留白
├── MainViewModel.kt           # 界面状态保存
└── MediaThumbnails.kt         # 视频缩略图缓存
```

## 核心机制

- `PlayerRepository` 是播放列表唯一写入口，内存状态更新后串行落盘，Service 与界面共享同一份权威状态。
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
