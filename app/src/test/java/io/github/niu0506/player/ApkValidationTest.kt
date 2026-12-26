package io.github.niu0506.player

import io.github.niu0506.player.update.ApkValidation
import io.github.niu0506.player.update.verifyApkChecksum
import org.junit.Assert.assertEquals
import org.junit.Test

class ApkValidationTest {

    @Test
    fun `missing expected checksum is rejected`() {
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum(null, SHA256_ABC))
        assertEquals(ApkValidation.MISSING_CHECKSUM, verifyApkChecksum("", SHA256_ABC))
    }

    @Test
    fun `matching checksum is accepted`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC))
    }

    @Test
    fun `checksum comparison ignores case`() {
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC.uppercase(), SHA256_ABC))
        assertEquals(ApkValidation.OK, verifyApkChecksum(SHA256_ABC, SHA256_ABC.uppercase()))
    }

    @Test
    fun `mismatched checksum is flagged`() {
        assertEquals(
            ApkValidation.INVALID,
            verifyApkChecksum(SHA256_ABC.dropLast(1) + "0", SHA256_ABC)
        )
    }
}
