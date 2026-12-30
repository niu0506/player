package io.github.niu0506.player.domain

/*
 * 息屏 / 亮屏的视频播放策略。
 * 只接管视频：音频在息屏后仍留在后台正常播放；用户手动暂停的视频也不接管。
 */

/**
 * 息屏时是否暂停当前视频并记住「亮屏后续播」。
 *
 * 只对视频生效：音频在息屏后仍留在后台正常播放；本来就没在播（用户已暂停）也不接管。
 */
internal fun shouldPauseVideoOnScreenOff(isVideo: Boolean, playWhenReady: Boolean): Boolean =
    isVideo && playWhenReady

/**
 * 亮屏时是否恢复由息屏暂停的视频。
 *
 * [pausedByScreenOff] 表示这次暂停是息屏触发的：用户手动暂停、或期间已切换到音频时不恢复。
 */
internal fun shouldResumeVideoOnScreenOn(isVideo: Boolean, pausedByScreenOff: Boolean): Boolean =
    isVideo && pausedByScreenOff
