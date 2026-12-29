// 媒体库外观与空态渲染（筛选计数、骨架屏、搜索/筛选/权限/扫描空态），以及扫描反馈的界面编排。
package io.github.niu0506.player.ui.library

import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import io.github.niu0506.player.R
import io.github.niu0506.player.ScanOutcome
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.domain.MediaFilter
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.domain.mediaMatchesFilter
import io.github.niu0506.player.domain.mediaMatchesQuery
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.ui.common.ShapeBackgrounds
import kotlinx.coroutines.Job

/** 媒体库外观控制器：筛选计数、骨架屏、空态/搜索/权限/扫描态渲染。 */
@Suppress("TooManyFunctions", "LongParameterList")
internal class LibraryChromeController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val adapterReady: () -> Boolean,
    private val adapterItemCount: () -> Int,
    private val playlistProvider: () -> List<MediaItemData>,
    private val libraryFilterProvider: () -> MediaFilter,
    private val searchActiveProvider: () -> Boolean,
    private val scanInProgressProvider: () -> Boolean,
    private val permissionDeniedCountProvider: () -> Int,
    private val onRetryLoad: () -> Unit,
    private val onSetFilter: (MediaFilter) -> Unit,
    private val onOpenAppSettings: () -> Unit,
    private val onRequestStoragePermission: () -> Unit,
    private val onEmptyLibraryAction: () -> Unit,
) {
    var isLoading: Boolean = false
        private set

    init {
        // 搜索框与骨架屏的静态背景：原由 XML drawable 提供，现统一由代码生成。
        binding.libraryPage.searchInput.background = ShapeBackgrounds.searchInput(activity)
        styleSkeleton(binding.libraryPage.librarySkeleton)
    }

    private fun styleSkeleton(group: ViewGroup) {
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (child is ViewGroup) styleSkeleton(child) else child.background = ShapeBackgrounds.skeleton(activity)
        }
    }
    private var loadFailed: Boolean = false
    private var stateActionHandler: (() -> Unit)? = null

    fun showLoading() {
        isLoading = true
        refreshChrome()
    }

    fun beginRetry() {
        if (isLoading) return
        loadFailed = false
        isLoading = true
        refreshChrome()
    }

    fun onLoadResult(failed: Boolean) {
        isLoading = false
        loadFailed = failed
    }

    fun invokeStateAction() {
        stateActionHandler?.invoke()
    }

    fun refreshChrome() {
        if (!adapterReady()) return
        val page = binding.libraryPage
        val playlist = playlistProvider()
        val filter = libraryFilterProvider()

        // 筛选 Chip 带计数：让「有多少条」在点击前就能看到
        val videoCount = playlist.count { mediaKindOf(it) == MediaKind.VIDEO }
        val audioCount = playlist.size - videoCount
        styleFilterChip(page.chipAll, filter == MediaFilter.ALL, playlist.size)
        styleFilterChip(page.chipVideo, filter == MediaFilter.VIDEO, videoCount)
        styleFilterChip(page.chipAudio, filter == MediaFilter.AUDIO, audioCount)

        page.tvCount.text = if (playlist.isEmpty()) {
            activity.getString(R.string.library_meta_empty)
        } else {
            activity.getString(
                R.string.library_meta,
                playlist.size,
                playlist.map { it.folderKey }.filter { it.isNotBlank() }.distinct().size,
            )
        }
        refreshState()
    }

    /**
     * 媒体库筛选 Chip：选中为「实心强调色」表示用户当前选中的容器，
     * 因此文字必须用 on_primary（对实心 primary 5.26:1 / 7.53:1），
     * 不能用 on_primary_container（会掉到 2.03:1 / 1.64:1）。
     */
    private fun styleFilterChip(chip: TextView, selected: Boolean, count: Int) {
        val playlistEmpty = playlistProvider().isEmpty()
        chip.background = ShapeBackgrounds.chip(activity, selected)
        chip.setTextColor(
            ContextCompat.getColor(activity, if (selected) R.color.on_primary else R.color.text_secondary)
        )
        val label = when (chip.id) {
            R.id.chip_all -> activity.getString(R.string.filter_all)
            R.id.chip_video -> activity.getString(R.string.filter_video)
            else -> activity.getString(R.string.filter_audio)
        }
        chip.text = if (playlistEmpty) label else "$label  $count"
        chip.contentDescription = if (playlistEmpty) label else "$label，$count 项"
        chip.isSelected = selected
    }

    fun refreshState() {
        if (!adapterReady()) return
        val page = binding.libraryPage
        // 首次加载且没有数据：走骨架屏，不走居中转圈 + 插图的空态
        if (isLoading && playlistProvider().isEmpty() && adapterItemCount() == 0) {
            page.recyclerPlaylist.visibility = View.INVISIBLE
            page.libraryState.visibility = View.GONE
            setSkeletonVisible(true)
            return
        }
        setSkeletonVisible(false)
        when {
            isLoading -> showState(
                showProgress = true,
                title = activity.getString(R.string.loading_library_title),
            )
            loadFailed -> showState(
                iconRes = R.drawable.ic_hint_error,
                iconTint = R.color.error,
                title = activity.getString(R.string.library_load_failed_title),
                body = activity.getString(R.string.library_load_failed_body),
                actionText = activity.getString(R.string.action_retry),
                action = { onRetryLoad() },
            )
            searchActiveProvider() -> showSearchState()
            else -> showFilterOrEmptyState(playlistProvider())
        }
    }

    private fun showSearchState() {
        val page = binding.libraryPage
        val query = page.searchInput.text?.toString().orEmpty().trim()
        if (query.isEmpty()) {
            showState(
                iconRes = R.drawable.ic_search,
                iconTint = R.color.text_tertiary,
                title = activity.getString(R.string.search_empty_query),
            )
            return
        }
        val found = playlistProvider().count { mediaMatchesQuery(it, query) }
        if (found == 0) {
            showState(
                iconRes = R.drawable.ic_empty_media,
                title = activity.getString(R.string.search_no_result, query),
                actionText = activity.getString(R.string.search_clear),
                action = { page.searchInput.setText("") },
            )
        } else {
            hideState()
        }
    }

    private fun showFilterOrEmptyState(playlist: List<MediaItemData>) {
        val filter = libraryFilterProvider()
        if (filter != MediaFilter.ALL && playlist.isNotEmpty()) {
            val count = playlist.count { mediaMatchesFilter(it, filter) }
            if (count == 0) {
                showState(
                    iconRes = R.drawable.ic_empty_media,
                    title = activity.getString(
                        if (filter == MediaFilter.VIDEO) R.string.filter_empty_video else R.string.filter_empty_audio
                    ),
                    actionText = activity.getString(R.string.filter_empty_action),
                    action = { onSetFilter(MediaFilter.ALL) },
                )
                return
            }
        }
        if (playlist.isEmpty()) {
            showEmptyState()
            return
        }
        hideState()
    }

    private fun showEmptyState() {
        when {
            scanInProgressProvider() -> showState(
                showProgress = true,
                title = activity.getString(R.string.scanning_loading_title),
            )
            permissionDeniedCountProvider() > 0 -> {
                val permanently = permissionDeniedCountProvider() >= 2
                showState(
                    iconRes = R.drawable.ic_lock,
                    iconTint = R.color.primary,
                    title = activity.getString(R.string.permission_title),
                    body = activity.getString(
                        if (permanently) R.string.permission_settings_body else R.string.permission_body
                    ),
                    actionText = activity.getString(
                        if (permanently) R.string.permission_settings_action else R.string.permission_action
                    ),
                    action = { if (permanently) onOpenAppSettings() else onRequestStoragePermission() },
                )
            }
            else -> showState(
                iconRes = R.drawable.ic_empty_media,
                title = activity.getString(R.string.empty_library_title),
                body = activity.getString(R.string.empty_library_body),
                actionText = activity.getString(R.string.empty_library_action),
                action = { onEmptyLibraryAction() },
            )
        }
    }

    private fun showState(
        iconRes: Int? = null,
        iconTint: Int? = null,
        showProgress: Boolean = false,
        title: String,
        body: String? = null,
        actionText: String? = null,
        action: (() -> Unit)? = null,
    ) {
        val page = binding.libraryPage
        page.recyclerPlaylist.visibility = View.INVISIBLE
        page.libraryState.visibility = View.VISIBLE
        page.stateProgress.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (iconRes != null && !showProgress) {
            page.stateIcon.visibility = View.VISIBLE
            page.stateIcon.setImageResource(iconRes)
            page.stateIcon.imageTintList = iconTint?.let {
                ColorStateList.valueOf(ContextCompat.getColor(activity, it))
            }
        } else {
            page.stateIcon.visibility = View.GONE
        }
        page.stateTitle.text = title
        page.stateTitle.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        page.stateBody.text = body.orEmpty()
        page.stateBody.visibility = if (body.isNullOrBlank()) View.GONE else View.VISIBLE
        if (!actionText.isNullOrBlank() && action != null) {
            page.stateAction.visibility = View.VISIBLE
            page.stateAction.text = actionText
            stateActionHandler = action
        } else {
            page.stateAction.visibility = View.GONE
            stateActionHandler = null
        }
    }

    private fun hideState() {
        val page = binding.libraryPage
        page.libraryState.visibility = View.GONE
        page.recyclerPlaylist.visibility = View.VISIBLE
        stateActionHandler = null
    }

    /**
     * 骨架屏：仅在「首次加载且尚无数据」时显示，避免扫描刷新时列表闪空。
     * 动画用 alpha 呼吸表达「正在进行」；hide 路径由 [startSkeletonPulse] 自循环，
     * show/hide 均在入口 cancel，不残留回调。
     */
    private fun setSkeletonVisible(visible: Boolean) {
        val skeleton = binding.libraryPage.librarySkeleton
        skeleton.animate().cancel()
        if (!visible) {
            skeleton.visibility = View.GONE
            skeleton.alpha = 1f
            return
        }
        skeleton.visibility = View.VISIBLE
        skeleton.alpha = 1f
        startSkeletonPulse(skeleton)
    }

    /** 单轮呼吸结束后续接下一轮，形成循环；调用方已 cancel 前序动画。 */
    private fun startSkeletonPulse(skeleton: View) {
        skeleton.animate()
            .alpha(0.45f)
            .setDuration(900L)
            .setStartDelay(180L)
            .withEndAction {
                skeleton.animate()
                    .alpha(1f)
                    .setDuration(900L)
                    .withEndAction { if (skeleton.isVisible) startSkeletonPulse(skeleton) }
                    .start()
            }
            .start()
    }
}

// 扫描反馈编排：启动扫描、扫描中界面、终态提示与退后台复原；扫描执行仍归应用级协调器。

/** 扫描任务的提交与取消入口；由应用级 LibraryScanCoordinator 适配实现。 */
internal interface ScanCommands {
    fun startScan(silent: Boolean): Job

    fun cancelScans()
}

/** 扫描终态需要联动的宿主动作；由 MainActivity 适配实现。 */
internal interface ScanHost {
    fun replacePlaylist(list: List<MediaItemData>)

    fun rebuildQueue()

    fun syncAdapterPlayingState()
}

/** 扫描反馈的界面端口；测试用假实现记录调用序列。 */
internal interface ScanUi {
    /** 切换扫描中界面：按钮文案/可用性与进度可见性。 */
    fun setScanning(active: Boolean, manual: Boolean)

    /** 手动扫描无变化时在扫描按钮内联显示「无新增」。 */
    fun flashScanButtonNoChange()

    /** 顶部轻提示：静默扫描导入了新文件。 */
    fun showSilentAddedNotice(count: Int)

    /** 顶部轻提示：手动扫描的移除/新增合并提示。 */
    fun showManualResultNotice(removedCount: Int, addedCount: Int)

    /** 扫描失败横幅，带重试入口。 */
    fun showFailureBanner(onRetry: () -> Unit)

    fun refreshLibraryChrome()
}

/**
 * 扫描界面状态与结果渲染的协调器。
 *
 * 扫描查询与对账已在应用级协调器中完成；这里只决定何时进入/退出「扫描中」、
 * 如何处理终态，以及向界面发出哪些提示。
 */
internal class ScanFeedbackController(
    private val commands: ScanCommands,
    private val ui: ScanUi,
    private val hasStoragePermission: () -> Boolean,
    private val requestPermission: () -> Unit,
    private val host: ScanHost,
) {
    /**
     * 启动或复用一次扫描。
     *
     * 没有权限时不要进入「扫描中」状态：协调器会在权限检查处直接返回，
     * 若先置为扫描中，界面将收不到任何终态而一直转圈。
     */
    fun onScanTapped(silent: Boolean): Job {
        if (!hasStoragePermission()) {
            ui.setScanning(active = false, manual = false)
            return commands.startScan(silent)
        }
        ui.setScanning(active = true, manual = !silent)
        return commands.startScan(silent)
    }

    fun cancelScans() = commands.cancelScans()

    /** 渲染扫描终态并同步列表/队列；扫描本身已由协调器写入仓库。 */
    fun onOutcome(outcome: ScanOutcome) {
        ui.setScanning(active = false, manual = false)
        when (outcome) {
            is ScanOutcome.Failed -> handleFailure(outcome)
            is ScanOutcome.Finished -> handleFinished(outcome)
        }
    }

    /** 退到后台或重置本地数据：复原扫描按钮并结束扫描中状态。 */
    fun onStopped() {
        ui.setScanning(active = false, manual = false)
    }

    private fun handleFailure(outcome: ScanOutcome.Failed) {
        if (outcome.silent) return
        ui.showFailureBanner {
            if (hasStoragePermission()) onScanTapped(silent = false) else requestPermission()
        }
    }

    private fun handleFinished(outcome: ScanOutcome.Finished) {
        val result = outcome.result
        if (!outcome.changed) {
            if (!outcome.silent) {
                // 结果内联到扫描按钮，避免为「没有变化」再弹一条提示
                ui.flashScanButtonNoChange()
            }
            ui.refreshLibraryChrome()
            return
        }
        if (result.removedCount > 0) host.syncAdapterPlayingState()
        host.replacePlaylist(result.playlist)
        // 空列表也交由重建逻辑处理
        host.rebuildQueue()
        if (outcome.silent) {
            // 静默扫描也导入新文件，但不打断操作：只在列表顶部给轻提示
            if (result.addedCount > 0) ui.showSilentAddedNotice(result.addedCount)
        } else if (result.removedCount > 0 || result.addedCount > 0) {
            // 扫描结果统一走列表顶部内联提示，合并成一条，不再弹底部提示
            ui.showManualResultNotice(
                removedCount = result.removedCount,
                addedCount = result.addedCount,
            )
        }
        ui.refreshLibraryChrome()
    }
}
