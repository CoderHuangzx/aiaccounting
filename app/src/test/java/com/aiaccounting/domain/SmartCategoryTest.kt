package com.aiaccounting.domain

import org.junit.Assert.*
import org.junit.Test

class SmartCategoryTest {
    private fun expense(shop: String?, item: String? = null, hint: String? = null) =
        SmartCategory.suggest(TxType.EXPENSE, shop, item, hint)

    @Test
    fun 常见商户匹配二级分类() {
        for ((merchant, child) in mapOf(
            "瑞幸咖啡（南京店）" to "饮品", "美团外卖" to "外卖", "自如 ZIROOM" to "房租",
            "乐刻运动" to "运动健身", "滴滴出行" to "打车", "中国移动" to "话费", "地铁" to "公交地铁",
        )) assertEquals(merchant, child, expense(merchant)?.child)
    }

    @Test
    fun 结合商品和平台分类且不匹配广告() {
        assertEquals("水电", expense("自如", "燃气费")?.child)
        assertEquals("宽带", expense("中国移动", "宽带续费")?.child)
        assertEquals("家居", expense("x***3", "椅背靠垫", "日用百货")?.child)
        assertEquals("日用", expense(null, null, "日用百货")?.parent)
        assertEquals("运动健身", expense("支付宝", null, "运动户外")?.child)
        assertEquals("拿铁", SmartCategory.product(listOf("商品说明", "拿铁", "推荐手机壳")))
        assertNull(SmartCategory.product(listOf("推荐手机壳", "更多")))
        assertNull(expense("微信支付"))
    }

    @Test
    fun 收入独立匹配() {
        assertNull(SmartCategory.suggest(TxType.INCOME, "滴滴出行", null, null))
        assertEquals("月薪", SmartCategory.suggest(TxType.INCOME, "公司", "工资", null)?.child)
    }
}
