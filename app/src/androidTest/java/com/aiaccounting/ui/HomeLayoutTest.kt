package com.aiaccounting.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.aiaccounting.domain.DaySection
import com.aiaccounting.domain.HomeSummary
import com.aiaccounting.domain.Tx
import com.aiaccounting.domain.TxType
import com.aiaccounting.ui.home.HomeScreen
import com.aiaccounting.ui.home.HomeUiState
import com.aiaccounting.ui.theme.AIAccountingTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

class HomeLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun 隐藏金额覆盖汇总小计和单笔且待确认仍可打开() {
        val tx = Tx(1, TxType.EXPENSE, 2990, 1_700_000_000_000, 1, "饮品", "☕",
            accountId = 1, accountName = "微信", merchant = "瑞幸咖啡（城市广场北区商业街二号门店）")
        val state = HomeUiState(
            sections = listOf(DaySection(LocalDate.of(2026, 11, 22), "今天", 2990, 0, listOf(tx))),
            summary = HomeSummary(2990, 2990, 100000, "2026年11月"), loaded = true,
        )
        var opened = false
        compose.setContent {
            AIAccountingTheme {
                HomeScreen(state, pendingCount = 2, onPendingClick = { opened = true })
            }
        }
        compose.onNodeWithText("待确认账单").performClick()
        assertTrue(opened)
        compose.onNodeWithText("-29.90").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("toggleAmounts").performScrollTo().performClick()
        compose.onNodeWithText("29.90", substring = true).assertDoesNotExist()
        compose.onNodeWithText("1,000.00", substring = true).assertDoesNotExist()
        compose.onNodeWithText("1 笔").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("-29.90").assertDoesNotExist()
        compose.onNodeWithTag("toggleAmounts").performScrollTo().performClick()
        compose.onNodeWithText("-29.90").performScrollTo().assertIsDisplayed()
    }
}
