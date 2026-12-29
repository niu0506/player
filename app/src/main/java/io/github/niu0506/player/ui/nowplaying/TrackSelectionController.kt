// 轨道选择面板：把 Media3 轨道状态映射为可选列表并回写覆盖参数。
package io.github.niu0506.player.ui.nowplaying

import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import io.github.niu0506.player.R
import io.github.niu0506.player.ui.common.showSingleChoiceSheet

/** 轨道选择面板控制器：把 Media3 轨道状态映射为单选列表并回写覆盖参数。 */
@UnstableApi
internal class TrackSelectionController(
    private val activity: AppCompatActivity,
    private val controllerProvider: () -> MediaController?,
    private val immersive: () -> Boolean,
    private val onTrackChanged: () -> Unit,
) {
    private data class TrackOption(
        val label: String,
        val override: TrackSelectionOverride? = null,
        val disabled: Boolean = false,
    )

    private data class OptionsResult(
        val options: List<TrackOption>,
        val selectedIndex: Int,
        val concreteCount: Int,
    )

    fun show(trackType: Int, @StringRes titleRes: Int) {
        val ctrl = controllerProvider() ?: return
        val params = ctrl.trackSelectionParameters
        val result = buildOptions(ctrl, params, trackType)
        if (result.concreteCount == 0) {
            showEmpty(titleRes)
            return
        }
        activity.showSingleChoiceSheet(
            title = activity.getString(titleRes),
            options = result.options.map { it.label },
            selectedIndex = result.selectedIndex,
            immersive = immersive(),
        ) { index -> applyOption(ctrl, params, trackType, result.options[index]) }
    }

    private fun showEmpty(titleRes: Int) {
        // 没有可选轨道：在面板内显示空态，不用底部提示打断
        activity.showSingleChoiceSheet(
            title = activity.getString(titleRes),
            options = emptyList(),
            selectedIndex = 0,
            immersive = immersive(),
            emptyHint = activity.getString(R.string.track_empty_hint),
            onSelected = {},
        )
    }

    private fun buildOptions(
        ctrl: MediaController,
        params: TrackSelectionParameters,
        trackType: Int,
    ): OptionsResult {
        val disabled = params.disabledTrackTypes.contains(trackType)
        val override = params.overrides.values.firstOrNull { it.type == trackType }
        val options = mutableListOf<TrackOption>()
        // 字幕可关闭；音轨不提供关闭，避免静音后难恢复
        if (trackType == C.TRACK_TYPE_TEXT) {
            options += TrackOption(activity.getString(R.string.track_off), disabled = true)
        }
        options += TrackOption(activity.getString(R.string.track_auto))
        val autoIndex = options.lastIndex
        var selectedIndex = if (disabled) 0 else autoIndex
        var concreteCount = 0
        for (group in ctrl.currentTracks.groups) {
            if (group.type != trackType || !group.isSupported) continue
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                concreteCount++
                val optionIndex = options.size
                options += TrackOption(
                    label = formatTrackLabel(
                        group.getTrackFormat(trackIndex),
                        activity.getString(R.string.track_fallback, concreteCount),
                    ),
                    override = TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
                )
                if (isTrackSelected(group, trackIndex, override)) selectedIndex = optionIndex
            }
        }
        return OptionsResult(options, selectedIndex, concreteCount)
    }

    private fun isTrackSelected(
        group: Tracks.Group,
        trackIndex: Int,
        override: TrackSelectionOverride?,
    ): Boolean = if (override != null) {
        override.mediaTrackGroup == group.mediaTrackGroup &&
            override.trackIndices.firstOrNull() == trackIndex
    } else {
        group.isTrackSelected(trackIndex)
    }

    private fun applyOption(
        ctrl: MediaController,
        params: TrackSelectionParameters,
        trackType: Int,
        option: TrackOption,
    ) {
        val newParams = params.buildUpon().apply {
            when {
                option.disabled -> {
                    clearOverridesOfType(trackType)
                    setTrackTypeDisabled(trackType, true)
                }
                option.override != null -> {
                    setTrackTypeDisabled(trackType, false)
                    setOverrideForType(option.override)
                }
                else -> {
                    clearOverridesOfType(trackType)
                    setTrackTypeDisabled(trackType, false)
                }
            }
        }.build()
        ctrl.trackSelectionParameters = newParams
        onTrackChanged()
    }
}

/** 轨道名称：优先用媒体自带的标签 / 语言，其次编码与 MIME，最后回退到序号文案。 */
internal fun formatTrackLabel(format: Format, fallback: String): String {
    val named = listOfNotNull(
        format.label?.takeIf { it.isNotBlank() },
        format.language?.takeIf { it.isNotBlank() && it != "und" },
    ).distinct()
    if (named.isNotEmpty()) return named.joinToString(" · ")
    return format.codecs?.substringBefore('.')?.takeIf { it.isNotBlank() }
        ?: format.sampleMimeType?.takeIf { it.isNotBlank() }
        ?: fallback
}
