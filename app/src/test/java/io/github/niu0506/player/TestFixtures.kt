// 单元测试共享夹具：哈希常量与媒体条目构造。
package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.model.MediaItemData

/** SHA-256("abc") 的已知向量。 */
internal const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

/** 仅用于比较 URI 的列表条目。 */
internal fun item(uri: String): MediaItemData = MediaItemData(FakeUri(uri), uri)

/** 构造带元数据的列表条目。 */
internal fun item(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

/** Redesign 逻辑测试使用的媒体条目构造。 */
internal fun media(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)
