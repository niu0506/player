package io.github.niu0506.player

import android.content.Intent
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.canUseOriginalMediaUri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalMediaStoreTest {

    @Test
    fun `only persistable intent grants can be persisted`() {
        assertFalse(ExternalMediaStore.canPersist(0))
        assertFalse(ExternalMediaStore.canPersist(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(
            ExternalMediaStore.canPersist(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        )
    }

    @Test
    fun `media store uris are used directly only with matching partition permission`() {
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = true,
                hasAudioAccess = false,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external_primary/audio/media/2",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://com.android.providers.downloads.documents/document/1",
                hasVideoAccess = true,
                hasAudioAccess = true,
            )
        )
    }
}
