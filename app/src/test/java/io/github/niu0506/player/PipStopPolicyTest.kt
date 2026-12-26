package io.github.niu0506.player

import io.github.niu0506.player.domain.shouldPauseOnStopped
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipStopPolicyTest {

    @Test
    fun `closing pip while screen is on pauses playback`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = true,
        ))
    }

    @Test
    fun `locking screen in pip keeps background audio playing`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `explicit pip exit still pauses even if the screen is off`() {
        assertTrue(shouldPauseOnStopped(
            pipExitPendingPause = true,
            isInPipMode = true,
            isScreenInteractive = false,
        ))
    }

    @Test
    fun `ordinary stop outside pip does not pause`() {
        assertFalse(shouldPauseOnStopped(
            pipExitPendingPause = false,
            isInPipMode = false,
            isScreenInteractive = true,
        ))
    }
}
