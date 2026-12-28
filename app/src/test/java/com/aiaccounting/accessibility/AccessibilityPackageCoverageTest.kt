package com.aiaccounting.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 无障碍 XML 里写了 packageNames，服务里也必须把同样的包放进 WATCHED_PACKAGES。
 * 支付宝曾经只写在 XML 里、漏在代码里 → 账单详情页的事件一进来就被丢掉。
 */
class AccessibilityPackageCoverageTest {

    private fun xmlFile(): File {
        val direct = File("src/main/res/xml/accessibility_order_service.xml")
        return if (direct.exists()) direct else File("app/src/main/res/xml/accessibility_order_service.xml")
    }

    @Test
    fun `读屏监听包名与无障碍配置保持一致`() {
        val xml = xmlFile().readText()
        val configured = Regex("""android:packageNames="([^"]+)"""")
            .find(xml)?.groupValues?.get(1)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
            ?: emptySet()
        assertTrue("配置里应包含支付宝", "com.eg.android.AlipayGphone" in configured)
        assertEquals("WATCHED_PACKAGES 必须覆盖 XML 的全部包名", configured, OrderAccessibilityService.WATCHED_PACKAGES)
    }
}
