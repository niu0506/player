package io.github.niu0506.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 备份 / 换机规则一致性：两份 XML 的排除项必须同步。
 *
 * 数据库、外部副本、待删除队列与更新下载登记都只属于当前安装；新增可重建数据时
 * 如果只改了一边，这里会失败，提醒把 backup_rules.xml 与 data_extraction_rules.xml 一起更新。
 */
class BackupRulesTest {

    private val xmlDir = File("src/main/res/xml")

    private val expectedExcludes = setOf(
        "database/player.db",
        "database/player.db-wal",
        "database/player.db-shm",
        "file/external_media/",
        "file/pending_deletes/",
        "sharedpref/update_download.xml",
    )

    private fun parse(name: String): Element =
        DocumentBuilderFactory.newInstance()
            .newDocumentBuilder()
            .parse(File(xmlDir, name))
            .documentElement

    private fun childElement(root: Element, tag: String): Element =
        root.getElementsByTagName(tag).item(0) as Element

    private fun excludes(root: Element, scopeTag: String? = null): Set<String> {
        val scope = if (scopeTag == null) root else childElement(root, scopeTag)
        val nodes = scope.getElementsByTagName("exclude")
        val result = mutableSetOf<String>()
        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as Element
            result += "${element.getAttribute("domain")}/${element.getAttribute("path")}"
        }
        return result
    }

    @Test
    fun `legacy full backup excludes the same set as cloud and device transfer`() {
        assertEquals(expectedExcludes, excludes(parse(BACKUP_RULES)))
    }

    @Test
    fun `cloud backup and device transfer exclude the same set`() {
        val root = parse(DATA_EXTRACTION_RULES)

        assertEquals(expectedExcludes, excludes(root, "cloud-backup"))
        assertEquals(expectedExcludes, excludes(root, "device-transfer"))
    }

    @Test
    fun `cloud backup requires encryption capabilities`() {
        val root = parse(DATA_EXTRACTION_RULES)
        val cloud = childElement(root, "cloud-backup")

        assertEquals("true", cloud.getAttribute("disableIfNoEncryptionCapabilities"))
    }

    @Test
    fun `only the update download prefs are excluded from shared prefs`() {
        val excludedSharedPrefs = excludes(parse(BACKUP_RULES))
            .filter { it.startsWith("sharedpref/") }
            .map { it.removePrefix("sharedpref/") }
            .toSet()

        assertEquals(setOf("update_download.xml"), excludedSharedPrefs)
        // 主题与亮度偏好是用户设置，应继续参与备份
        assertFalse(excludedSharedPrefs.contains("appearance.xml"))
        assertFalse(excludedSharedPrefs.contains("gesture_settings.xml"))
    }

    private companion object {
        const val BACKUP_RULES = "backup_rules.xml"
        const val DATA_EXTRACTION_RULES = "data_extraction_rules.xml"
    }
}
