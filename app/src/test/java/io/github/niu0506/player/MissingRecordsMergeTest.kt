package io.github.niu0506.player

import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.mergeMissingRecords
import org.junit.Assert.assertEquals
import org.junit.Test

class MissingRecordsMergeTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `first miss starts at count one`() {
        val result = mergeMissingRecords(emptyMap(), listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now, 1)), result)
    }

    @Test
    fun `repeated miss keeps first time and increments count`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 2))
        val result = mergeMissingRecords(current, listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 3)), result)
    }

    @Test
    fun `observed uri is removed`() {
        val current = mapOf(
            "a" to MissingInfo(now - 1_000, 1),
            "b" to MissingInfo(now - 1_000, 1)
        )
        val result = mergeMissingRecords(current, emptyList(), listOf("a"), emptySet(), now)
        assertEquals(mapOf("b" to MissingInfo(now - 1_000, 1)), result)
    }

    @Test
    fun `removed uri wins over missing and observed`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), setOf("a"), now)
        assertEquals(emptyMap<String, MissingInfo>(), result)
    }

    @Test
    fun `same uri observed and missing stays missing and increments`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 2)), result)
    }
}
