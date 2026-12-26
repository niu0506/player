package io.github.niu0506.player

import android.os.Build
import io.github.niu0506.player.domain.DeleteStrategy
import io.github.niu0506.player.domain.resolveDeleteStrategy
import org.junit.Assert.assertEquals
import org.junit.Test

/** 媒体文件删除路径选择：版本边界与旧版写权限的组合。 */
class DeleteStrategyTest {

    @Test
    fun `api 30 and above always uses the system delete request`() {
        // 写权限在 Q 及以上不参与判定
        listOf(Build.VERSION_CODES.R, Build.VERSION_CODES.TIRAMISU, 37).forEach { sdk ->
            assertEquals(
                DeleteStrategy.SYSTEM_DELETE_REQUEST,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = false),
            )
            assertEquals(
                DeleteStrategy.SYSTEM_DELETE_REQUEST,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = true),
            )
        }
    }

    @Test
    fun `api 29 deletes directly and may reuse the system consent flow`() {
        listOf(false, true).forEach { granted ->
            assertEquals(
                DeleteStrategy.DIRECT_DELETE_WITH_CONSENT,
                resolveDeleteStrategy(Build.VERSION_CODES.Q, hasLegacyWritePermission = granted),
            )
        }
    }

    @Test
    fun `api 28 and below deletes directly when write permission is granted`() {
        listOf(Build.VERSION_CODES.P, Build.VERSION_CODES.N).forEach { sdk ->
            assertEquals(
                DeleteStrategy.DIRECT_DELETE_LEGACY,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = true),
            )
        }
    }

    @Test
    fun `api 28 and below asks for write permission first when it is missing`() {
        listOf(Build.VERSION_CODES.P, Build.VERSION_CODES.N).forEach { sdk ->
            assertEquals(
                DeleteStrategy.REQUEST_WRITE_PERMISSION,
                resolveDeleteStrategy(sdk, hasLegacyWritePermission = false),
            )
        }
    }
}
