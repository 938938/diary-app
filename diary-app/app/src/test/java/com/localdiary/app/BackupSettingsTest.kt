package com.localdiary.app

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.xmlpull.v1.XmlPullParser

/** 일기가 구글 드라이브로 올라가지 않는지 확인한다(R1). */
@RunWith(RobolectricTestRunner::class)
class BackupSettingsTest {
    private val app = RuntimeEnvironment.getApplication()

    @Test
    fun `자동 백업이 꺼져 있다`() {
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun `클라우드 백업에서 모든 영역을 제외한다`() {
        val excluded = mutableSetOf<String>()
        val parser = app.resources.getXml(R.xml.data_extraction_rules)
        var section = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            when (parser.name) {
                "exclude" -> if (section == "cloud-backup") {
                    assertEquals(".", parser.getAttributeValue(null, "path"))
                    excluded += parser.getAttributeValue(null, "domain")
                }
                else -> section = parser.name
            }
        }
        val allDomains = listOf("root", "file", "database", "sharedpref").flatMap { listOf(it, "device_$it") } + "external"
        assertEquals(allDomains.toSet(), excluded)
    }
}
