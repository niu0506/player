# player（影音盒）

Android 本地音视频播放器：Kotlin + 单 Activity + `MediaSessionService` 前台服务，播放内核为 **Media3 / ExoPlayer**，本地数据用 **Room** 持久化。界面采用 **Modern Technology** 设计系统（冷灰阶分层表面 + 点缀蓝表示可操作 + 青绿表示播放状态），支持浅色/深色主题；历史设计稿与实拍截图见 [docs/ui-redesign/](docs/ui-redesign/)。

- 包名 / applicationId：`io.github.niu0506.player`
- 应用名：影音盒
- 最低支持 Android 7.0（API 24）

## 界面与交互（Modern Technology）

- **三目的地底部导航**：`媒体`（默认首页）/ `播放` / `设置`，顶部大标题 + 内容区，底部 60dp 导航；媒体库/设置页有当前媒体时常驻迷你播放栏，播放页不显示迷你栏，全屏/画中画隐藏全部页面 chrome。
- **主题**：`Theme.Material3.DayNight.NoActionBar`，`values/` 冷灰白浅色与 `values-night/` 近黑深色使用同名语义 token（37 对，`bg`、`surface_raised`、`primary`、`playback`、`error` 等）；尺寸统一由 `values/dimens.xml`（4dp 基线 8 档间距、5 档圆角）与 `TextAppearance.Player.*`（8 级字阶）提供；设置中可选「跟随系统 / 浅色 / 深色」，持久化在 `appearance` SharedPreferences，由 `ThemeController` 在应用启动与切换时应用到 `AppCompatDelegate`。媒体控件叠在视频上，使用固定深色的 `media_*` chrome，不随浅色主题变浅。
- **媒体库**：
  - 大标题「媒体库」+ 项目/文件夹数量、搜索按钮、Tonal 扫描按钮；筛选 Chip（全部 / 视频 / 音频）与排序入口。
  - 视频行异步加载真实 MediaStore 缩略图（`ContentResolver.loadThumbnail`，低版本 `MediaMetadataRetriever` 回退，采样缩放到最长边 256px、12MB LruCache、失败负缓存、复用校验），失败回退胶片瓦片；音频行使用等宽编号牌。当前项（无论播放或暂停）用左侧 2.5dp 青绿指示条 + 向右淡出的渐变底标识；已看完使用青绿勾 + 文案；进度 2dp 细线；行与行之间以 1dp 发丝线分隔（连续列表，非独立卡片）。缩略图 56×40dp / 圆角 7dp。
  - 默认模式按 `folderKey` 显示文件夹分组头（`Movies / 电影 / 科幻` 这样的可读路径）与组内数量；名称/时长/自定义模式为平铺权威顺序。
  - 搜索模式（顶部搜索框、自动聚焦、实时匹配文件名/文件夹、隐藏底部导航与迷你栏、结果附带文件夹路径、空查询/无结果/清除搜索状态）。筛选与搜索不改仓库数据。
  - 排序：`默认（文件夹自然序）`、`按名称（自然序，跨文件夹）`、`按时长（从短到长，跨文件夹，未知时长置后）`、`自定义`（仅在手动排序后出现）。从自定义切回派生排序时确认覆盖；排序结果会作为权威播放列表顺序持久化，正在播放不中断。
  - 单项操作：行尾 `⋮` 打开底部操作抽屉（继续播放/播放、多选、删除文件或移出播放列表）；长按行进入**多选**（底部上下文栏、全选/取消全选、批量删除确认，按设备文件/外部来源分别说明后果）；从右向左滑动露出 dangerContainer 背景与「删除」，松手后行复位并进入确认流程。
  - 完整状态：首次加载用骨架屏（与真实行同构的占位 + 1200ms 微光）、空库引导扫描、权限被拒绝（再次拒绝后引导系统设置）、手动扫描中、扫描结果/失败横幅（失败可重试）、筛选无结果、搜索无结果、仓库加载失败自动重试提示。
- **迷你播放栏**：64dp 高、20dp 圆角、`surfaceRaised` + 1dp 描边；`PlayerSurfaceController` 将全 App 唯一的 `PlayerView` 托管在根级 `MaterialCardView` 中，折叠时把该卡片的 bounds/圆角变形到迷你栏 64×40dp 视频瓦片，播放中实时显示视频画面；音频使用声纹波瓦片。显示标题、状态/时间（播放中、已暂停、缓冲中、播放完毕）、播放/暂停（结束态为重播）、下一项（无下一项禁用）与底部 2dp 青瓷进度线。无当前项时隐藏。
- **迷你栏 ↔ 播放页**：同一 `PlayerView`/`TextureView` 实例不重挂载，只动画更新位置、尺寸与圆角；展开 320ms Emphasized Decelerate，收起 280ms Emphasized Accelerate，可被后续操作打断。竖屏播放页舞台或全屏/画中画时均保持同一实例；退出到其他页面时视频收起为迷你预览，音频直接隐藏画面宿主。
- **播放页**：顶栏（收起、文件夹、队列）；视频 16:9 圆角舞台或音频声纹牌（`AudioSigilView` 由 URI+文件名确定性生成静态 9 根竖条，不伪造频谱/封面）；24sp 标题、类型/文件夹元信息、30sp 等宽已播时间码；主播放键 68dp 琥珀圆形；工具区固定两行等宽 Chip（无需横向滑动）：播放模式（顺序/列表循环/单曲循环/随机，四态互斥，状态文字同步）、倍速、音轨、字幕（仅视频）、小窗（仅视频）、全屏（仅视频）；「接下来播放」条打开队列；无当前媒体时播放空态。
- **精确进度条**：`PrecisionSeekBar` 自定义 View；48dp 触摸区，按在轨道任意位置即吸附目标时间，松手才 `seekTo` 一次；拖动中时间码实时显示目标（琥珀）；手指纵向离开轨道超过阈值进入 1/4 灵敏度细调并每秒轻触觉；取消手势不 seek；拖动期间全屏 chrome 不自动收起；支持 TalkBack Slider 语义、±10s 滚动动作与 ±1 分钟自定义动作。
- **播放队列**：底部抽屉显示完整权威顺序与当前项青瓷高亮；右侧把手拖拽（`ItemTouchHelper`，拖起轻微抬升 + 触觉，落位一次性提交 `PlayerRepository.movePlaylistItem(from, to)`，不打断播放）；拖动中不重绑被拖行；关闭抽屉/空队列引导回媒体页；随机播放开启时把手禁用并提示原因；TalkBack 提供「上移一项 / 下移一项」动作并播报新位置。
- **倍速 / 音轨 / 字幕**：统一底部抽屉。倍速 7 档为 4 列网格 Chip（当前档琥珀容器）；音轨/字幕为 56dp 单选行；空轨道在抽屉内显示空态；全屏沉浸时隐藏抽屉窗口系统栏；选择逻辑与旧版（字幕可关闭、音轨不可关闭、指定/自动）一致。
- **全屏与 PiP**：全屏横屏使用固定媒体色自定义 chrome —— 顶部功能性遮罩内返回、标题、时间、电量；底部进度行（`PrecisionSeekBar` + 时间）+ 控制行（左播放模式、中上一项/播放暂停/下一项、右倍速/音轨/字幕/小窗）；播放中单击切换显隐并 3 秒自动收起，暂停/拖动时不收起；`GestureController` 沿用原双击三分区、横滑 seek 松手提交、左亮度右音量、顶边保护带、多指作废与亮度记忆，只替换浮层样式；PiP 自动进入/退出、宽高比、无缝缩放、sourceRectHint 改读根级播放卡片矩形，退出小窗/关闭时保留原有暂停逻辑。
- **设置页**：外观（主题）、播放（亮度跟随系统，显示手动/系统状态）、存储与数据（重置本地数据，危险色行 + 破坏性确认）、关于与更新（检查更新行内状态 + 保留原下载/校验/安装对话框）。原「更多」PopupMenu 已移除。
- **提示与对话框**：保留 `HintHost` 的 2s / 3.5s / 6s 时长、纯提示去重、串行队列、撤销回调身份校验、小窗回退 Toast；新样式为 `surfaceHighest` 16dp 圆角、语义图标、48dp 操作触摸区，并通过 `HintMetrics` 自动避让迷你栏/底部导航/多选上下文栏/全屏。删除、批量删除、排序覆盖、重置、全部播放失败使用统一主题确认对话框：破坏性操作使用 `error` 实心/文字语义。

## 功能

### 媒体库与顺序模型

- 扫描 MediaStore 的视频与音频；同一文件夹条目聚合，默认排序为「文件夹自然序 + 文件名自然序」（`naturalCompare` 同时识别阿拉伯数字与中文数词，`第二季` < `第十季`；`compareFolderPath` 按 `/` 分段比较，`第2季` 目录排在 `第10季` 之前）。
- 音频过滤铃声、通知音、闹钟、非音乐与录音；新增条目时长须 ≥ 5 秒，时长未知/过短不入库。
- 扫描：手动「扫描」全量对账；无变化时按钮内联「无新增」2 秒；结果在列表顶部内联横幅显示（4 秒自动收起，可点按收起）；失败显示错误横幅 + 「重试」。启动静默扫描 + MediaStore ContentObserver（800ms 去抖）对账，仅新增时轻提示。
- 缺失文件：至少第二次未见且距首次缺失满 24 小时才移除；外部卷全部挂载并持完整读权限时可先按 URI 单条复核确认后立即移除。外部打开/分享入列条目不参与缺失对账。
- **顺序模式 `PlaylistOrderMode`**（新）：`DEFAULT`（文件夹自然序）/ `NAME`（文件名自然序，跨文件夹）/ `DURATION`（时长升序，跨文件夹）/ `MANUAL`（自定义）。
  - 名称/时长会重排权威播放列表并经现有 `planQueueDiff` 以 Move 同步队列，不重建正在播放队列；默认行为与旧版一致。
  - 队列拖拽把当前顺序切到 `MANUAL` 并持久化；启动加载时 `MANUAL` 原样保留数据库顺序，不被自然序重排覆盖；扫描只追加新发现条目到末尾、不改变已有条目相对顺序；外部打开加入的条目也追加末尾（派生排序模式仍按规则排序）；「重置本地数据」清除顺序偏好恢复 `DEFAULT`。
  - 模式存现有 Room `kv` 表（key `playlistOrderMode`），表结构仍为 version 3，无需迁移。

### 播放

- 后台与锁屏播放：`MediaSessionService` + `WAKE_MODE_LOCAL`，通知与锁屏使用 Media3 默认控件。
- 断点续播（按 URI，服务实时位置优先）、自动连播、顺序播完暂停、播放模式四态（顺序/列表循环/单曲循环/随机，互斥）、倍速 7 档（0.5 / 0.75 / 1 / 1.25 / 1.5 / 2 / 3）。
- 多音轨与字幕：字幕关闭/自动/指定；音轨只提供自动/指定（不提供关闭避免静音）；选择来自 `MediaController` 当前轨道。
- 出错自动跳下一项，队尾但本轮还有未试条目则回到最前继续（单曲循环不回绕）；本轮全部失败才弹阻断弹窗引导重新扫描，后台也记录、回前台补弹。
- 仅播放视频时保持屏幕常亮；耳机拔出自动暂停；音频焦点交由 ExoPlayer。

### 手势与全屏

- 单击视频：全屏时切换 chrome；播放页竖屏下不隐藏页面控件；迷你视频瓦片单击展开播放页。
- 双击左/中/右 1/3：快退 15s / 播放暂停 / 快进 15s（迷你态不响应双击与滑动）。
- 横向滑动：拖动预览目标进度，松手 seek（整屏滑动约 1.2 倍时长）；竖向滑动：左半屏亮度、右半屏音量，浮层实时显示；位移逐帧累加、12dp 方向阈值、第二指落下作废本轮；顶边保护带（系统手势区/状态栏/32dp 取最大）整轮不响应，留给系统下拉。
- 亮度记忆于 `gesture_settings` 的 `manual_brightness`，设置「亮度跟随系统」清除并恢复系统亮度。
- 全屏横屏 `SENSOR_LANDSCAPE`、隐藏系统栏与刘海、按原始比例完整显示不裁剪；返回键优先退出全屏。全屏退出/旋转后由 `PlayerSurfaceController.onConfigurationChanged` 重新对齐同一画面宿主。
- 画中画：进入/退出动画锚点与 API31+ seamless resize；播放视频离开应用自动进入小窗（低版本 `onUserLeaveHint`）；暂停态也可手动进入小窗；小窗内铺满无圆角；关闭小窗时暂停播放并保留音量/进度。

### 播放列表与删除

- 外部来源（文件管理器打开/分享）加入后立即播放并尽力保留跨应用读权限；已在列表则直接定位；界面重建不重复触发同一 Intent。列表点在控制器未就绪时暂存，就绪后补播。
- 单条删除：长按/⋮/左滑触发。MediaStore 设备文件先确认（「删除设备文件？」）再走系统删除确认：Android 11+ `MediaStore.createDeleteRequest`；Android 10 先删除、被拒时转系统确认；Android 9 及以下申请写权限。外部来源立即从列表移除，不动原文件。
- 批量删除：多选确认按设备文件/外部来源分别说明；Android 11+ 一次 `createDeleteRequest` 删除多个设备文件，成功后批量移除列表条目并清除进度；Android 10 及以下退化为逐项既有确认/删除流程。外部来源批量移除立即生效并提供 6 秒撤销，撤销窗口结束才清理进度并落定；设备文件实际删除后不可撤销。
- 单条移除保留原有 6 秒撤销窗口、提示退出动画晚于下一笔删除的身份校验；新删除会先落定此前批/单笔撤销窗口。

### 设置页（原「更多」菜单）

- **主题**：跟随系统 / 浅色 / 深色，立即生效并持久化。
- **亮度跟随系统**：清除手动亮度并更新行内状态。
- **重置本地数据**：确认后取消扫描、作废待撤销删除、退出多选、重置本地库与顺序偏好并重新扫描。
- **检查更新**：检查 GitHub Releases `https://api.github.com/repos/niu0506/player/releases/latest`，行内显示「检查中… / 已是最新」或错误 Snackbar；更新包下载、校验、安装流程保持原实现：
  - `DownloadManager` 下载到应用专属外部目录 `files/updates`。
  - 安装前校验 APK 包名、归档 `versionName`、SHA-256（缺少 `digest` 按无法验证完整性取消并提示手动下载）。
  - `FileProvider` 交给系统安装器；Android 8+ 未授权时引导到「安装未知应用」；取消后不反复重算/重弹，重新触发走「检查更新」，授权回来自动续跑；升级后 `PackageReplacedReceiver` 清理残留安装包。

## 环境要求

- JDK 17+（CI 使用 JDK 21）
- Android SDK，路径写入 `local.properties` 的 `sdk.dir`
- `minSdk 24` / `targetSdk 37` / `compileSdk 37`
- Gradle 9.9.1（wrapper）、AGP 9.5.1、KSP 2.3.11

## 构建

```bash
./gradlew assembleDebug      # 调试包
./gradlew assembleRelease    # 发布包（无签名信息时产出 *-unsigned.apk）
./gradlew testDebugUnitTest  # 单元测试
./gradlew lintDebug          # 静态检查
```

签名信息优先读环境变量 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，其次读 `keystore.properties`（已被 `.gitignore` 忽略）；两者都缺失时本地构建跳过签名而不报错。

## 项目结构

```
app/src/main/java/io/github/niu0506/player/
├── MainActivity.kt      # PlayerApp（Application，进程级协调器装配）+ 入口 Activity：
│                        #   列表 UI、服务连接、队列差分、删除/撤销、外部打开、权限流程
├── MainViewModel.kt     # 界面保留状态：待打开/待播请求经 SavedStateHandle 跨重建保存
├── LibraryScanCoordinator.kt  # 应用级扫描用例：查询、缺失判定、对账，不随 Activity 取消
├── PlaybackCoordinator.kt     # PlaybackHost/Coordinator 与 LibraryResetCoordinator：
│                              #   播放副作用端口、错误事件、重置事务边界
├── PlaybackPolicy.kt    # 完成判定、续播、写入策略 + 失败轮次状态机 + 媒体类型推导
├── PlayerRepository.kt  # 数据层：MediaItemData、MediaKey、MediaStore 扫描器、自然序排序与对账、
│                        #   Room（playlist / progress / kv）与单一所有权内存状态、缺失文件记录
├── PlayerService.kt     # MediaSessionService：ExoPlayer 与 MediaSession 托管、断点续播、
│                        #   进度落盘（ProgressCache）、错误跳过与事件上报
├── PlayerUi.kt          # 手势（GestureController）、提示条（HintHost/HintHandle）；
│                        #   全屏/PiP 在 PlayerSurfaceController
├── PlaylistPolicy.kt    # 播放列表/位置判定纯函数 + 删除路径版本裁决（可单测）
├── ChromeMetrics.kt     # 外壳尺寸与底部留白计算（导航/迷你栏/多选栏）
├── ThemeController.kt   # 外观主题偏好：系统/浅色/深色，AppCompatDelegate 应用与持久化
├── LibraryAdapter.kt    # 新媒体库适配器：分组/平铺/搜索筛选、多选、进度 payload、缩略图、均衡条
├── MediaThumbnails.kt   # 视频缩略图异步采样与 LruCache/负缓存
├── PrecisionSeekBar.kt  # 精确拖动进度条：48dp 触摸、吸附、细调 1/4 灵敏度、无障碍 Slider
├── PlayerViews.kt       # 三个轻量自定义 View：音频声纹牌、比例容器、队列拖拽把手
├── PlayerSurfaceController.kt # 根级单 PlayerView 宿主：迷你/舞台/全屏/PiP 变形、全屏 chrome、insets
├── ModernSheets.kt      # 底部抽屉构建器：倍速网格、音轨/字幕、排序、主题、单项操作、确认对话框
├── QueueSheet.kt        # 播放队列抽屉、拖拽把手与无障碍上移/下移动作
├── UpdateStore.kt       # 更新的非界面状态：下载登记、APK 校验与清理，仅依赖应用 Context
└── UpdateManager.kt     # UpdateChecker + Activity 侧更新交互（下载、授权引导、安装器）+
                         #   PackageReplacedReceiver
app/src/test/java/io/github/niu0506/player/PlayerTests.kt     # JVM 纯逻辑测试（含顺序模式、队列差分、删除路径等）
app/src/test/java/io/github/niu0506/player/RedesignLogicTest.kt # 顺序模式/移动/批量移除/扫描追加测试
app/src/test/java/android/net/FakeUri.kt                   # 测试用的 Uri 替身
app/src/main/res/        # 布局、样式与图标：控制器 / 提示图标均为 vector 或 shape，
                         #   仅启动图标含 PNG（mipmap-xxxhdpi/ic_launcher.png）
```

## 技术栈

- **Media3 1.11.1**：`media3-exoplayer` + `media3-ui` + `media3-session`（播放渲染、MediaSession/PiP；应用自有控制层直接绑定 MediaController）
- **Room 2.8.5**（KSP 2.3.11 编译），三张表 `playlist` / `progress` / `kv`
- **AndroidX**：AppCompat 1.8.0、RecyclerView 1.4.0、Activity 1.13.0、Core KTX 1.19.1、Lifecycle 2.11.0、Material 1.14.0
- **kotlinx-coroutines 1.11.0**；视图绑定用 ViewBinding，主题为 Material3 DayNight（Modern Technology token）
- **Kotlin**：未声明独立的 Kotlin Gradle 插件，由 AGP 9 内置的 Kotlin 支持编译
- **测试**：JUnit 4.13.2 + `org.json`

## 核心机制

- **内存即读源与单一所有权**：`PlayerRepository` 是播放列表的唯一写入口，扫描、删除、撤销、外链入列、时长更新都走内存原子命令并立即发布，再经单并发 IO scope + Mutex 串行落盘；房间列表和 Service 只读同一权威状态，界面不再整表回写快照。写失败重试 2 次后通过 `writeFailures` 上报（界面只记日志）。
- **扫描与重置的应用作用域**：扫描由 `LibraryScanCoordinator` 在应用级 scope 执行，结果留在仓库，界面只消费终态；本地数据重置由 `LibraryResetCoordinator` 独占“停播/禁写 → 重建数据库 → 恢复落盘”事务，不随 Activity 取消。
- **播放端口与统一策略**：`PlaybackCoordinator` 经 `PlaybackHost` 窄接口驱动服务，取代全局 `PlaybackSession`；完成判定、续播、写入与界面展示统一走 `PlaybackProgressPolicy`；播放列表、进度、缺失记录、队列差分统一使用 `MediaKey`。
- **队列差分**：界面列表变化不整体重建播放队列，而是用 `planQueueDiff` 算出最小的 Add / Remove / Move / Replace 操作序列；当前播放项被移除或出现重复 URI 等异常时才整体重建。
- **进度状态机**：进度每 5 秒差量落盘，并在暂停、播放结束、换项、seek、内存紧张、任务移除、服务销毁、回到前台等时机补记；距末尾 `min(5s, 时长/10)` 内视为「已看完」，写入的是「位置 = 总时长」的完成标记，因此记录仍在但不再作为断点。
- **扫描对账**：`reconcilePlaylist` 合并扫描结果并刷新元数据，`decidePruneCandidates` 负责缺失判定（24 小时宽限期 + 完整权限/卷挂载时的即时确认），两者都是不依赖 Android API 的纯函数。
- **数据库**：Room `version = 3`、`exportSchema = false`，仅使用 `fallbackToDestructiveMigration(dropAllTables = true)`，没有 Migration，表结构变化即清库重建。

## 测试

`app/src/test/` 下有 47 个测试类、266 个 `@Test`，全部是 JVM 纯逻辑测试：`PlayerTests.kt`（45 类 248 个既有测试）+ `RedesignLogicTest.kt`（顺序模式/播放模式映射/移动/批量移除/扫描追加 18 个新测试）：自然序排序（含中文数词解析）、目录路径排序、载入重排、扫描对账与剪枝、进度写入/续播决策、进度缓存与媒体身份键状态机、队列差分、播放协调器命令、失败轮次跳过、更新包 SHA-256 与版本比较、缺失记录序列化等。

不依赖 Robolectric / Mockito / androidx.test，Android API 由 `unitTests.isReturnDefaultValues = true` 返回默认值；`android.net.Uri` 用测试目录下的 `FakeUri` 替身（仅 `equals` / `hashCode` / `toString` 有效）。

## 开发注意事项

- **版本唯一来源**：`version.json` 中的 `versionCode` / `versionName` / `notes` 是全项目唯一版本来源，构建脚本与 CI 都从这里读取；发布时递增版本并推送同名的 `v<versionName>` tag。
- **CI**：`.github/workflows/build.yml` 在 JDK 21 上跑单测与 lint、构建 Release APK，校验 tag 与 `versionName` 一致、用 `aapt2` 核对 APK `versionName`、用 `apksigner` 校验签名，并计算 SHA-256 生成 `.sha256` 附件；`v*` tag 强制要求签名，缺签名密钥直接失败。
- **更新包落点**：`DownloadManager` 只接受 `file://`，因此更新包直接下载到应用专属外部目录 `files/updates`（`setDestinationInExternalFilesDir`），校验与安装共用这一份，不要再复制到 `filesDir`，避免出现两份安装包。
- **更新校验口径**：版本比较与安装校验都用 `versionName`，不使用 `versionCode`；校验只覆盖包名、`versionName`、SHA-256，不做 APK 签名证书校验，因此 Release asset 必须带合法的 `sha256:` digest。
- **提示分层**：扫描结果、仓库加载失败用列表顶部内联提示（4 秒 / 8 秒）；按钮内联文案 2 秒；底部胶囊提示分短 2 秒、长 3.5 秒、带操作 6 秒，并对纯提示做 1.2 秒去重，小窗模式下退回系统 Toast。
- **播放器视图**：使用 `TextureView` 以支持圆角裁剪与小窗过渡，功耗和 HDR 表现不如 `SurfaceView`；如改回 `surface_view` 需同步去掉卡片圆角。
- **权限时机**：启动只申请 Android 13+ 的通知权限；媒体读权限在点击扫描、全部播放失败弹窗、重置数据完成后才申请。

## 已知限制

- 只扫描主外部存储卷（`EXTERNAL_CONTENT_URI`），SD 卡 / OTG 等可移动卷的媒体不会被导入。
- 时长未知或短于 5 秒的媒体不会自动入库，避免把提示音、片段混进列表。
- 字幕仅支持视频内嵌轨道，不支持外部 `.srt` / `.ass`。
- 前台服务通知使用 Media3 默认渠道与样式，未做自定义。
- 本轮 UI 实现以紧凑竖屏 + 横屏全屏为主；`sw600dp` 平板的双栏播放页/左侧 `NavigationRail` 尚未单独拆分布局，宽屏会使用同一套单列布局。
- 媒体库列表使用真实视频缩略图；音频仅显示声纹编号牌，未读取内嵌专辑封面。
- 运行时媒体身份统一为 `MediaKey`（去 query 与尾斜杠）；`playlist` 表仍保留原始 URI 字符串作为主键，`progress` / 缺失记录 / `lastItem` 在加载时归并并回写为 `MediaKey`。
- 「选中项」部分授权（`READ_MEDIA_VISUAL_USER_SELECTED`）下扫描不做特殊提示，缺失判定会更保守地依赖 24 小时宽限期。
- 外部打开与待播点击已放入 `MainViewModel` 的 `SavedStateHandle`；删除撤销窗口、全屏/PiP 等纯 UI 状态尚未完整持久化。

## License

MIT，见 [LICENSE](LICENSE)。
