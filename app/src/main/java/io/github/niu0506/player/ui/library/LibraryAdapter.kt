package io.github.niu0506.player.ui.library

import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.github.niu0506.player.R
import io.github.niu0506.player.data.formatTime
import io.github.niu0506.player.databinding.ItemLibraryHeaderBinding
import io.github.niu0506.player.databinding.ItemLibraryMediaBinding
import io.github.niu0506.player.domain.MediaFilter
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.displayFolderName
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.domain.mediaMatchesFilter
import io.github.niu0506.player.domain.mediaMatchesQuery
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.ui.common.MediaThumbnails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 媒体库列表的一行：文件夹分组头或真实媒体条目。 */
internal sealed class LibraryEntry {
    data class Header(val folderKey: String, val title: String, val count: Int) : LibraryEntry()
    data class Media(
        val item: MediaItemData,
        /** 在权威列表中的全局序号（从 1 起），用于音频编号牌。 */
        val globalIndex: Int,
    ) : LibraryEntry()
}

/**
 * 墨光媒体库适配器：分组/平铺、筛选/搜索、多选与行内进度。
 * 列表顺序完全来自仓库权威快照；适配器只负责按当前视图配置过滤与分组，不重排数据。
 */
internal class LibraryAdapter(
    private val onClick: (String) -> Unit,
    private val onLongClick: (String) -> Unit,
    private val onMoreClick: (String, View) -> Unit,
    private val getProgress: (String) -> Long,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private enum class ViewType { HEADER, MEDIA }

    private val progressPayload = Any()
    private val diffScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var diffJob: Job? = null
    // 单测需要同步装配这两项（submitList 依赖主线程 Looper）；生产只经 submitList/updateItem 修改。
    internal var rawPlaylist: List<MediaItemData> = emptyList()
    internal val entries = ArrayList<LibraryEntry>()

    var filter: MediaFilter = MediaFilter.ALL
    var query: String = ""
    var searchMode: Boolean = false
    var grouped: Boolean = true
    var selectionMode: Boolean = false
    var selectedKeys: Set<String> = emptySet()

    var currentPlayingUri: String? = null
        private set
    var isPlaying: Boolean = false
        private set

    val isDiffing: Boolean
        get() = diffJob?.isActive == true

    fun submitList(list: List<MediaItemData>) {
        rawPlaylist = list
        val newEntries = buildEntries(list)
        diffJob?.cancel()
        if (entries == newEntries) return
        val oldEntries = ArrayList(entries)
        diffJob = diffScope.launch {
            val myJob = coroutineContext[Job]
            val diff = DiffUtil.calculateDiff(diffCallback(oldEntries, newEntries))
            withContext(Dispatchers.Main) {
                if (myJob?.isActive != true) return@withContext
                entries.clear()
                entries.addAll(newEntries)
                diff.dispatchUpdatesTo(this@LibraryAdapter)
            }
        }
    }

    /**
     * 通用差分回调：submitList（后台线程）与 updateItem（主线程）共用。
     * 身份按「分组键 / 媒体 key」判定，内容按 data class 相等性判定。
     */
    private fun diffCallback(
        oldEntries: List<LibraryEntry>,
        newEntries: List<LibraryEntry>,
    ) = object : DiffUtil.Callback() {
        override fun getOldListSize(): Int = oldEntries.size
        override fun getNewListSize(): Int = newEntries.size

        override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
            // 以 old 为 when 主题，配合 smart cast 直接比较，避免重复写 `old is X && ...`
            return when (val old = oldEntries[oldItemPosition]) {
                is LibraryEntry.Header -> (newEntries[newItemPosition] as? LibraryEntry.Header)
                    ?.folderKey == old.folderKey
                is LibraryEntry.Media -> (newEntries[newItemPosition] as? LibraryEntry.Media)
                    ?.let { mediaKey(it.item.uri) == mediaKey(old.item.uri) } == true
            }
        }

        override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
            oldEntries[oldItemPosition] == newEntries[newItemPosition]
    }

    private fun buildEntries(list: List<MediaItemData>): List<LibraryEntry> {
        val searching = searchMode || query.isNotBlank()
        val visible = list.withIndex().filter { entry ->
            mediaMatchesFilter(entry.value, filter) && mediaMatchesQuery(entry.value, query)
        }
        if (!grouped || searching) {
            return visible.map { entry -> LibraryEntry.Media(entry.value, entry.index + 1) }
        }
        // 默认模式：沿用仓库的文件夹自然序，连续同目录的条目归为一组；未分组在末尾。
        val result = ArrayList<LibraryEntry>(visible.size + 4)
        var i = 0
        while (i < visible.size) {
            val folder = visible[i].value.folderKey
            var j = i
            while (j < visible.size && visible[j].value.folderKey == folder) j++
            val title = if (folder.isBlank()) "" else displayFolderName(folder)
            result.add(LibraryEntry.Header(folder, title, j - i))
            for (k in i until j) {
                val indexed = visible[k]
                result.add(LibraryEntry.Media(indexed.value, indexed.index + 1))
            }
            i = j
        }
        return result
    }

    /**
     * 单条时长回填等场景的局部更新；差分进行中返回 false 让调用方整表提交。
     *
     * 与 [submitList] 共用同一个 DiffUtil 回调，只派发精确的增删改事件：
     * 不使用整表刷新，因为那会让 RecyclerView 重绑全部可见行、丢弃 ViewHolder 复用，
     * 列表越长代价越大（扫描目录时可能上千行）。
     *
     * 该路径的回调在主线程同步执行：单条内容变化，差分规模为 O(列表长度)，
     * 相比一次全量重绑仍然便宜得多。
     */
    fun updateItem(item: MediaItemData): Boolean {
        if (isDiffing) return false
        val index = rawPlaylist.indexOfFirst { mediaKey(it.uri) == mediaKey(item.uri) }
        if (index < 0) return false
        if (rawPlaylist[index] == item) return true
        rawPlaylist = rawPlaylist.toMutableList().also { it[index] = item }

        // 条目结构（分组/筛选/搜索）可能因该条内容变化而改变，交给 DiffUtil 算出精确增删改。
        val newEntries = buildEntries(rawPlaylist)
        diffJob?.cancel()
        val diff = DiffUtil.calculateDiff(diffCallback(entries, newEntries))
        entries.clear()
        entries.addAll(newEntries)
        diff.dispatchUpdatesTo(this)
        return true
    }

    fun setCurrentPlaying(uri: String?, playing: Boolean = false) {
        val old = currentPlayingUri
        val oldPlaying = isPlaying
        if (old == uri && oldPlaying == playing) return
        currentPlayingUri = uri
        isPlaying = playing
        val oldKey = old?.let { mediaKey(it).value }
        val newKey = uri?.let { mediaKey(it).value }
        val changed = LinkedHashSet<String>()
        oldKey?.let { changed.add(it) }
        newKey?.let { changed.add(it) }
        for (key in changed) {
            val position = entries.indexOfFirst { it is LibraryEntry.Media && mediaKey(it.item.uri).value == key }
            if (position >= 0) notifyItemChanged(position)
        }
    }

    fun refreshProgress(uri: String?) {
        val key = uri?.let { mediaKey(it).value } ?: return
        val position = entries.indexOfFirst { it is LibraryEntry.Media && mediaKey(it.item.uri).value == key }
        if (position >= 0) notifyItemChanged(position, progressPayload)
    }

    fun refreshAllProgress() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount, progressPayload)
    }

    fun updateSelection(selectionMode: Boolean, selectedKeys: Set<String>) {
        // 保存不可变快照：调用方（MainActivity）持有的是会被原地增删的 LinkedHashSet，
        // 若这里直接保存引用，`this.selectedKeys == selectedKeys` 永远成立，导致多选时
        // 数量更新但列表项收不到 notifyItemRangeChanged，勾选图标停留在旧状态。
        val snapshot = selectedKeys.toSet()
        if (this.selectionMode == selectionMode && this.selectedKeys == snapshot) return
        val modeChanged = this.selectionMode != selectionMode
        val oldKeys = this.selectedKeys
        this.selectionMode = selectionMode
        this.selectedKeys = snapshot
        if (itemCount <= 0) return
        if (modeChanged) {
            // 进入/退出多选改变行结构（⋮ 与勾选框互换），必须整表刷新
            notifyItemRangeChanged(0, itemCount)
            return
        }
        // 勾选状态只变化在被点选的条目：逐行 notify，避免重绑所有可见行
        // （重绑会让正在播放行的均衡器动画相位归零，视觉跳变）。
        val changed = LinkedHashSet<String>()
        oldKeys.forEach { if (it !in snapshot) changed.add(it) }
        snapshot.forEach { if (it !in oldKeys) changed.add(it) }
        changed.forEach { key ->
            val position = entries.indexOfFirst {
                it is LibraryEntry.Media && mediaKey(it.item.uri).value == key
            }
            if (position >= 0) notifyItemChanged(position)
        }
    }

    fun allVisibleKeys(): Set<String> =
        entries.filterIsInstance<LibraryEntry.Media>().mapTo(LinkedHashSet()) { mediaKey(it.item.uri).value }

    fun mediaAt(position: Int): MediaItemData? =
        (entries.getOrNull(position) as? LibraryEntry.Media)?.item

    override fun getItemCount(): Int = entries.size

    override fun getItemViewType(position: Int): Int = when (entries.getOrNull(position)) {
        is LibraryEntry.Header -> ViewType.HEADER.ordinal
        is LibraryEntry.Media -> ViewType.MEDIA.ordinal
        null -> ViewType.MEDIA.ordinal
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == ViewType.HEADER.ordinal) {
            HeaderVH(ItemLibraryHeaderBinding.inflate(inflater, parent, false))
        } else {
            MediaVH(ItemLibraryMediaBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is HeaderVH -> {
                val entry = entries.getOrNull(position) as? LibraryEntry.Header ?: return
                holder.binding.headerTitle.text = entry.title.ifBlank {
                    holder.itemView.context.getString(R.string.folder_ungrouped)
                }
                holder.binding.headerCount.text =
                    holder.itemView.context.getString(R.string.header_group_count, entry.count)
            }
            is MediaVH -> {
                val entry = entries.getOrNull(position) as? LibraryEntry.Media ?: return
                bindMedia(holder, entry, position)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (holder is MediaVH && payloads.isNotEmpty() && payloads.all { it === progressPayload }) {
            val entry = entries.getOrNull(position) as? LibraryEntry.Media ?: return
            // 进度快路径只更新元信息与进度条，不动缩略图与均衡器动画
            bindMeta(holder, entry)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindMedia(holder: MediaVH, entry: LibraryEntry.Media, position: Int) {
        val b = holder.binding
        val context = holder.itemView.context
        val item = entry.item
        val key = mediaKey(item.uri).value
        val kind = mediaKindOf(item)
        val selected = selectionMode && key in selectedKeys
        val active = currentPlayingUri?.let { mediaKey(it).value } == key
        val playingNow = active && isPlaying

        b.rowRoot.isSelected = selected
        b.rowRoot.setBackgroundResource(
            when {
                selected -> R.drawable.bg_row_selected
                active -> R.drawable.bg_row_current
                else -> R.drawable.bg_row_ripple
            }
        )
        // 当前项（播放或暂停）：左侧青绿指示条 + 渐变底，只强调这一行
        b.curIndicator.visibility = if (active && !selected) View.VISIBLE else View.GONE
        // 分组内首行不画分隔线，让分组头成为视觉起点
        val isFirstInGroup = position > 0 && entries.getOrNull(position - 1) !is LibraryEntry.Media
        b.topHairline.visibility = if (isFirstInGroup) View.INVISIBLE else View.VISIBLE
        b.tvName.text = item.name
        b.btnMore.visibility = if (selectionMode) View.GONE else View.VISIBLE
        b.btnMore.contentDescription = context.getString(R.string.item_more_desc, item.name)
        b.ivCheckbox.visibility = if (selectionMode) View.VISIBLE else View.GONE
        b.ivCheckbox.setImageResource(if (selected) R.drawable.ic_checkbox_on else R.drawable.checkbox_off)

        holder.cancelEqualizer()
        b.ivThumb.tag = key
        if (kind == MediaKind.AUDIO) {
            b.ivThumb.visibility = View.GONE
            b.tilePlaceholder.visibility = View.GONE
            b.audioTile.visibility = View.VISIBLE
            b.playingBadge.visibility = View.GONE
            b.tvAudioIndex.text = String.format(Locale.US, "%02d", entry.globalIndex)
            if (active) {
                b.audioTile.setBackgroundResource(R.drawable.bg_audio_tile_active)
                b.tvAudioIndex.visibility = View.GONE
                b.audioEq.visibility = View.VISIBLE
                b.tvAudioIndex.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                holder.startEqualizer(
                    bars = arrayOf(b.audioBar1, b.audioBar2, b.audioBar3),
                    playing = playingNow,
                )
            } else {
                b.audioTile.setBackgroundResource(R.drawable.bg_audio_tile)
                b.tvAudioIndex.visibility = View.VISIBLE
                b.audioEq.visibility = View.GONE
                b.tvAudioIndex.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            }
        } else {
            b.audioTile.visibility = View.GONE
            b.playingBadge.visibility = if (active) View.VISIBLE else View.GONE
            val cached = MediaThumbnails.cached(key)
            if (cached != null) {
                b.ivThumb.setImageBitmap(cached)
                b.ivThumb.visibility = View.VISIBLE
                b.tilePlaceholder.visibility = View.GONE
            } else {
                b.ivThumb.setImageDrawable(null)
                b.ivThumb.visibility = View.GONE
                b.tilePlaceholder.visibility = View.VISIBLE
                if (!MediaThumbnails.isFailed(key)) {
                    MediaThumbnails.load(context, item.uri.toString()) { bitmap: Bitmap? ->
                        if (b.ivThumb.tag == key && bitmap != null) {
                            b.ivThumb.setImageBitmap(bitmap)
                            b.ivThumb.visibility = View.VISIBLE
                            b.tilePlaceholder.visibility = View.GONE
                        }
                    }
                }
            }
            if (active) {
                holder.startEqualizer(
                    bars = arrayOf(b.eqBar1, b.eqBar2, b.eqBar3),
                    playing = playingNow,
                )
            }
        }

        val primary = ContextCompat.getColor(
            context,
            if (selected) R.color.on_primary_container else R.color.text_primary,
        )
        b.tvName.setTextColor(primary)
        bindMeta(holder, entry)
    }

    private fun bindMeta(holder: MediaVH, entry: LibraryEntry.Media) {
        val b = holder.binding
        val context = holder.itemView.context
        val item = entry.item
        val key = mediaKey(item.uri).value
        val kind = mediaKindOf(item)
        val selected = selectionMode && key in selectedKeys
        val active = currentPlayingUri?.let { mediaKey(it).value } == key
        val playingNow = active && isPlaying
        val progress = getProgress(item.uri.toString())
        val duration = item.duration
        val kindLabel = context.getString(if (kind == MediaKind.VIDEO) R.string.meta_video else R.string.meta_audio)
        val neutral = ContextCompat.getColor(
            context,
            if (selected) R.color.on_primary_container else R.color.text_secondary,
        )
        val playbackColor = ContextCompat.getColor(
            context,
            if (selected) R.color.on_primary_container else R.color.playback,
        )

        var text: String
        var color = neutral
        var iconRes = 0
        var showProgress = false
        var progressInt = 0
        when {
            progress > 0 && duration > 0 && PlaybackProgressPolicy.isFinished(progress, duration) -> {
                text = "$kindLabel · ${formatTime(duration)} · ${context.getString(R.string.progress_finished)}"
                color = playbackColor
                iconRes = R.drawable.ic_check
                showProgress = true
                progressInt = 1000
            }
            progress > 0 && duration > 0 && active -> {
                text = context.getString(
                    if (playingNow) R.string.playing_progress else R.string.meta_paused_current,
                    formatTime(progress),
                )
                color = playbackColor
                showProgress = true
                progressInt = ((progress * 1000L) / duration).toInt().coerceIn(0, 1000)
            }
            progress > 0 && duration > 0 -> {
                text = "$kindLabel · ${context.getString(R.string.progress_range, formatTime(progress), formatTime(duration))}"
                showProgress = true
                progressInt = ((progress * 1000L) / duration).toInt().coerceIn(0, 1000)
            }
            duration > 0 -> text = "$kindLabel · ${formatTime(duration)}"
            else -> text = kindLabel
        }
        if (searchMode && item.folderKey.isNotBlank()) {
            text = displayFolderName(item.folderKey) + " · " + text
        }
        b.tvMeta.text = text
        b.tvMeta.setTextColor(color)
        if (iconRes != 0) {
            b.tvMeta.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
            b.tvMeta.compoundDrawablePadding = (4 * context.resources.displayMetrics.density).toInt()
            TextViewCompat.setCompoundDrawableTintList(b.tvMeta, ColorStateList.valueOf(color))
        } else {
            b.tvMeta.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
        }
        b.rowProgress.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (showProgress) b.rowProgress.progress = progressInt
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is MediaVH) holder.cancelEqualizer()
        super.onViewRecycled(holder)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        diffJob?.cancel()
        diffScope.cancel()
    }

    private class HeaderVH(val binding: ItemLibraryHeaderBinding) :
        RecyclerView.ViewHolder(binding.root)

    inner class MediaVH(val binding: ItemLibraryMediaBinding) :
        RecyclerView.ViewHolder(binding.root) {
        private val animators = ArrayList<ObjectAnimator>()

        init {
            binding.rowRoot.setOnClickListener {
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val entry = entries.getOrNull(position) as? LibraryEntry.Media ?: return@setOnClickListener
                onClick(entry.item.uri.toString())
            }
            binding.rowRoot.setOnLongClickListener {
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                val entry = entries.getOrNull(position) as? LibraryEntry.Media ?: return@setOnLongClickListener false
                onLongClick(entry.item.uri.toString())
                true
            }
            binding.btnMore.setOnClickListener { view ->
                val position = bindingAdapterPosition
                if (position == RecyclerView.NO_POSITION) return@setOnClickListener
                val entry = entries.getOrNull(position) as? LibraryEntry.Media ?: return@setOnClickListener
                onMoreClick(entry.item.uri.toString(), view)
            }
        }

        fun startEqualizer(bars: Array<View>, playing: Boolean) {
            cancelEqualizer()
            if (!playing) return
            // 仅当前可见行运行一个轻量循环；暂停/回收立即取消。
            bars.forEachIndexed { index, bar ->
                val animator = ObjectAnimator.ofFloat(bar, View.SCALE_Y, 0.45f, 1f, 0.55f, 0.95f, 0.45f)
                animator.duration = 820L + index * 140L
                animator.startDelay = index * 90L
                animator.repeatCount = ObjectAnimator.INFINITE
                animator.start()
                animators.add(animator)
            }
        }

        fun cancelEqualizer() {
            animators.forEach { animator ->
                try {
                    animator.cancel()
                } catch (_: Exception) {
                    // 动画已结束或已取消时忽略。
                }
            }
            animators.clear()
            // 重置可能残留的缩放
            binding.audioBar1.scaleY = 1f
            binding.audioBar2.scaleY = 1f
            binding.audioBar3.scaleY = 1f
            binding.eqBar1.scaleY = 1f
            binding.eqBar2.scaleY = 1f
            binding.eqBar3.scaleY = 1f
        }
    }
}
