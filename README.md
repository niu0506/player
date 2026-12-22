# 影音盒（player）

Android 本地音视频播放器：Kotlin + 单 Activity + `MediaSessionService` 前台服务，播放内核为 **Media3 / ExoPlayer**，本地数据用 **Room** 持久化。界面采用 **Modern Technology** 设计系统，支持浅色 / 深色主题。

- 应用名：影音盒
- 包名：`io.github.niu0506.player`
- 当前版本：1.8.2（`version.json`）
- 最低支持：Android 7.0（API 24）
- 设计稿与实拍截图：[docs/ui-redesign/](docs/ui-redesign/)

## 功能

### 媒体库

- 扫描 MediaStore 视频与音频，过滤铃声、通知音、闹钟、非音乐与录音；新增条目时长须 ≥ 5 秒。
- 默认按「文件夹自然序 + 文件名自然序」分组；支持 `默认 / 名称 / 时长 / 自定义` 四种排序，自定义顺序持久化。
- 搜索文件名或文件夹、全部/视频/音频筛选、骨架屏、空库/无结果/权限拒绝/扫描失败等完整状态。
- 手动扫描与启动静默扫描；MediaStore 内容变化 800ms 去抖对账；无权限时不会进入虚假的“扫描中”。
- 缺失文件至少第二次未见且距首次缺失满 24 小时才移除；外部打开/分享入列条目不参与缺失对账。
- 长按多选、左滑或操作抽屉删除；外部来源条目只从播放列表移除，MediaStore 文件走系统删除确认并清理进度。

### 播放与界面

- `MediaSessionService` + ExoPlayer 支持后台、锁屏与通知播放；按 URI 断点续播。
- 顺序 / 列表循环 / 单曲循环 / 随机四种互斥播放模式；倍速 7 档：0.5 / 0.75 / 1 / 1.25 / 1.5 / 2 / 3。
- 多音轨与内嵌字幕选择；播放失败自动跳过，整轮全部失败时弹窗引导重新扫描。
- 迷你播放栏、播放页、全屏与画中画共用同一个 `PlayerView`，切换只改变 bounds、圆角和缩放模式，不重建解码 Surface。
- 播放页：视频 16:9 舞台或音频声纹牌、播放模式/倍速/音轨/字幕/小窗/全屏工具区、“接下来播放”。
- 全屏手势：单击显隐 chrome，双击左/中/右快退 15s/播放暂停/快进 15s，横滑预览并松手 seek，左亮度右音量；`ACTION_CANCEL` 会丢弃本次手势，不提交 seek。
- `PrecisionSeekBar`：48dp 触摸区、按下吸附、松手只 seek 一次、纵向 1/4 灵敏度细调、TalkBack Slider 动作。
- 画中画：自动进入/退出、宽高比、API 31+ seamless resize、`sourceRectHint`；锁屏或 Activity 停止不会被误判为关闭小窗。

### 播放队列

- 底部队列抽屉显示完整权威顺序、当前项高亮；拖拽排序或 TalkBack 上移/下移。
- 拖拽提交使用条目的 URI key（`PlayerRepository.movePlaylistItemByKey`），抽屉打开期间扫描增删列表也不会移错条目。
- 支持删除撤销窗口；随机播放时禁用拖拽。

### 外部文件与更新

- 文件管理器打开或分享（`ACTION_VIEW` / `ACTION_SEND`）的文件会立即播放并加入列表。
- 外部文件优先申请持久读权限；来源只给临时权限时复制到应用私有目录 `filesDir/external_media`，避免重启后留下打不开的死条目。
- 检查更新走 GitHub Releases；`DownloadManager` 下载到应用专属目录，安装前校验包名、`versionName` 与 SHA-256，校验通过后经 `FileProvider` 交给系统安装器。
- 更新包下载中或暂停时点击“检查更新”会显示明确状态；暂停的下载按系统 `DownloadManager` 能力引导到系统下载管理继续。

### 设置

- 主题跟随系统 / 浅色 / 深色。
- 亮度跟随系统，清除手动亮度。
- 重置本地数据（播放列表、进度、缺失记录、顺序偏好）。
- 检查更新与应用版本信息。

## 环境要求

- JDK 17+（CI 使用 JDK 21）
- Android SDK，路径写入 `local.properties` 的 `sdk.dir`
- `minSdk 24` / `targetSdk 37` / `compileSdk 37`
- Gradle 9.9.1（wrapper）、AGP 9.5.3、KSP 2.3.11

## 构建

```bash
./gradlew assembleDebug      # 调试包
./gradlew assembleRelease    # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew testDebugUnitTest  # JVM 单元测试
./gradlew lintDebug          # 静态检查
```

签名信息优先读环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次读 `keystore.properties`（已被 `.gitignore` 忽略）。两者都缺失时本地构建跳过签名而不报错。

## 技术栈

- **Media3 1.11.1**：`media3-exoplayer` / `media3-ui` / `media3-session`
- **Room 2.8.5**：`playlist` / `progress` / `kv` 三张表，schema version 3
- **AndroidX**：AppCompat 1.8.0、RecyclerView 1.4.0、Activity 1.13.0、Core KTX 1.19.1、Lifecycle 2.11.0、Material 1.14.0
- **kotlinx-coroutines 1.11.0**；ViewBinding + Material3 DayNight
- **测试**：JUnit 4.13.2 + `org.json`

## 项目结构

```
app/src/main/java/io/github/niu0506/player/
├── MainActivity.kt            # PlayerApp + 入口 Activity：列表、服务连接、队列差分、删除、外部打开、权限
├── MainViewModel.kt           # SavedStateHandle 保留待打开/待播请求
├── LibraryScanCoordinator.kt  # 应用级扫描：查询、缺失判定、对账，不随 Activity 取消
├── PlaybackCoordinator.kt     # PlaybackHost / PlaybackCoordinator / LibraryResetCoordinator
├── PlaybackPolicy.kt          # 进度判定、续播、失败轮次、播放模式与媒体类型纯逻辑
├── PlaylistPolicy.kt          # 列表/队列差分与删除路径判定纯函数
├── PlayerRepository.kt        # 数据层：MediaItemData、MediaKey、扫描、排序、Room、缺失记录
├── PlayerService.kt           # MediaSessionService：ExoPlayer、MediaSession、进度落盘、错误跳过
├── PlayerSurfaceController.kt # 单 PlayerView 宿主：迷你/舞台/全屏/PiP、chrome、insets
├── PlayerUi.kt                # GestureController、HintHost、提示与通用 UI 辅助
├── QueueSheet.kt              # 队列抽屉、拖拽与无障碍上移/下移
├── PrecisionSeekBar.kt        # 精确进度条
├── PlayerViews.kt             # 音频声纹牌、比例容器、队列拖拽把手
├── LibraryAdapter.kt          # 媒体库列表、分组/筛选/多选/进度
├── MediaThumbnails.kt         # 视频缩略图异步采样与缓存
├── ModernSheets.kt            # 底部抽屉与确认对话框构建器
├── ThemeController.kt         # 主题偏好持久化与应用
├── ChromeMetrics.kt           # 外壳尺寸、导航/迷你栏/多选栏留白
├── ExternalMediaStore.kt      # 外部文件持久授权与私有目录复制兜底
├── UpdateStore.kt             # 更新下载登记、APK 校验与清理
└── UpdateManager.kt           # 检查更新、下载、授权引导、安装器
```

测试位于 `app/src/test/java/io/github/niu0506/player/`：`PlayerTests.kt`、`RedesignLogicTest.kt`，以及 `FakeUri.kt`。

## 核心机制

- **单一数据源**：`PlayerRepository` 是播放列表唯一写入口；内存状态更新后经单并发 IO scope + Mutex 串行落盘，Service 与界面只读同一份权威状态。
- **应用级协调器**：扫描由 `LibraryScanCoordinator` 执行；本地数据重置由 `LibraryResetCoordinator` 以“停播/禁写 → 重建数据库 → 恢复落盘”事务完成。
- **队列差分**：`planQueueDiff` 计算最小 Add/Remove/Move/Replace 操作；连续 Add 仅在下标相邻时合并。当前项被移除必须整体重建时，从旧队列中保留其后继作为新的起始项，避免跳回第一首。
- **进度状态机**：每 5 秒差量落盘，并在暂停、结束、换项、seek、回前台等时机补记；末尾 `min(5s, 时长/10)` 内写入完成标记。
- **扫描对账**：`reconcilePlaylist` 与 `decidePruneCandidates` 为纯函数，负责合并扫描结果与 24 小时缺失宽限期判断。
- **数据库**：Room `version = 3`、`exportSchema = false`，仅使用 `fallbackToDestructiveMigration(dropAllTables = true)`，表结构变化即清库重建。

## 测试

- `app/src/test/` 共 48 个测试类、270 个 `@Test`，全部为 JVM 纯逻辑测试。
- 覆盖自然序排序、目录排序、载入重排、扫描对账与剪枝、进度写入/续播、进度缓存与媒体身份键、队列差分、播放协调器、错误跳过、更新包校验、外部媒体授权策略等。
- 不依赖 Robolectric / Mockito / androidx.test；Android API 通过 `unitTests.isReturnDefaultValues = true` 返回默认值，`Uri` 使用 `FakeUri` 替身。

## 发布与开发注意事项

- `version.json` 中的 `versionCode` / `versionName` / `notes` 是唯一版本来源；发布时递增版本并推送同名 `v<versionName>` tag。
- CI（`.github/workflows/build.yml`）在 JDK 21 上运行单测与 lint、构建 Release APK，校验 tag 与 `versionName`、APK `versionName` 与签名，并生成 `.sha256` 附件；`v*` tag 强制要求签名。
- 更新包使用 `DownloadManager` 下载到 `files/updates`，校验与安装共用这一份，不复制到 `filesDir`。
- 更新校验使用 `versionName` 与 SHA-256，不校验 APK 签名证书；Release asset 必须提供合法的 `sha256:` digest。
- `TextureView` 用于圆角裁剪与小窗过渡，功耗和 HDR 表现不如 `SurfaceView`；切回 `surface_view` 需同步去掉卡片圆角。

## 已知限制

- 只扫描主外部存储卷（`EXTERNAL_CONTENT_URI`），SD 卡 / OTG 等可移动卷媒体不会自动导入。
- 时长未知或短于 5 秒的媒体不会自动入库。
- 字幕仅支持视频内嵌轨道，不支持外部 `.srt` / `.ass`。
- 前台服务通知使用 Media3 默认渠道与样式，未做自定义。
- 宽屏 `sw600dp` 的双栏播放页 / `NavigationRail` 尚未单独拆分布局。
- 音频仅显示声纹编号牌，不读取内嵌专辑封面。
- 部分授权（`READ_MEDIA_VISUAL_USER_SELECTED`）下扫描不额外提示，缺失判定更保守地依赖 24 小时宽限期。
- 删除撤销窗口、全屏/PiP 等纯 UI 状态尚未完整跨进程持久化。

## License

MIT，见 [LICENSE](LICENSE)。
