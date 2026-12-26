package io.github.niu0506.player

import io.github.niu0506.player.update.isDownloadedVersionInstalled
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedVersionInstalledTest {

    @Test
    fun `same version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.15"))
    }

    @Test
    fun `newer installed version counts as installed`() {
        assertTrue(isDownloadedVersionInstalled("1.5.15", "1.5.16"))
    }

    @Test
    fun `older installed version is not installed yet`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", "1.5.14"))
    }

    @Test
    fun `unknown installed version is not treated as installed`() {
        assertFalse(isDownloadedVersionInstalled("1.5.15", null))
    }
}
