package io.github.niu0506.player

import io.github.niu0506.player.domain.displayedProgressValue
import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayedProgressTest {

    @Test
    fun `playing item follows the live position`() {
        assertEquals(60_000L, displayedProgressValue(50_000, 60_000, 180_000))
    }

    @Test
    fun `live position at the end shows the stored completion marker`() {
        // 列表时长 190s 大于播放器时长 180s：实时位置在末尾，但必须显示完成标记
        assertEquals(190_000L, displayedProgressValue(190_000, 180_000, 180_000))
    }

    @Test
    fun `missing record or unknown player duration keeps the live position`() {
        assertEquals(180_000L, displayedProgressValue(0, 180_000, 180_000))
        assertEquals(180_000L, displayedProgressValue(190_000, 180_000, 0))
        assertEquals(60_000L, displayedProgressValue(190_000, 60_000, 0))
    }
}
