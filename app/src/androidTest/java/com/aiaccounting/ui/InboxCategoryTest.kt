package com.aiaccounting.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aiaccounting.data.local.CategoryEntity
import com.aiaccounting.domain.Tx
import com.aiaccounting.domain.TxType
import com.aiaccounting.ui.inbox.InboxSheet
import com.aiaccounting.ui.theme.AIAccountingTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InboxCategoryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun 取消不入账并可选择子分类且只改这一笔() {
        val tx = Tx(42, TxType.EXPENSE, 1290, 1_700_000_000_000, 1, "其他", "📦",
            accountId = 1, accountName = "微信", merchant = "商户甲")
        val list = listOf(
            CategoryEntity(1, "其他", "📦", "EXPENSE"),
            CategoryEntity(2, "餐饮", "🍜", "EXPENSE"),
            CategoryEntity(3, "饮品", "☕", "EXPENSE", parentId = 2),
            CategoryEntity(4, "工资", "💰", "INCOME"),
        )
        var result: Triple<Long, Long?, Boolean>? = null
        compose.setContent {
            AIAccountingTheme {
                InboxSheet(listOf(tx), list, { id, category, learn -> result = Triple(id, category, learn) }, {}, {}, {})
            }
        }
        compose.onNodeWithText("商户甲").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertNull(result) }
        compose.onNodeWithText("商户甲").performClick()
        compose.onNodeWithText("工资").assertDoesNotExist()
        compose.onNodeWithText("餐饮").performClick()
        compose.onNodeWithText("饮品").performClick()
        compose.onNodeWithText("记住这家商户的分类").performClick()
        compose.onNodeWithText("确认入账").performClick()
        compose.runOnIdle { assertEquals(Triple(42L, 3L, false), result) }
    }
}
