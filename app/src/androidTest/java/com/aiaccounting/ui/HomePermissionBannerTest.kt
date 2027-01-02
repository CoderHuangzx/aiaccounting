package com.aiaccounting.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import com.aiaccounting.ui.home.HomeScreen
import com.aiaccounting.ui.home.HomeUiState
import com.aiaccounting.ui.theme.AIAccountingTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** 首页顶部的「通知读取权限已关闭」红条。 */
class HomePermissionBannerTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun content(missing: Boolean, onClick: () -> Unit = {}) {
        composeRule.setContent {
            AIAccountingTheme {
                HomeScreen(
                    state = HomeUiState(),
                    notificationPermissionMissing = missing,
                    onOpenNotificationPermission = onClick,
                )
            }
        }
    }

    @Test
    fun 权限被关时首页显示红条并能点击跳转() {
        var clicked = false
        content(missing = true) { clicked = true }

        composeRule.onNodeWithTag("permissionWarning").assertIsDisplayed()
        composeRule.onNodeWithText("通知读取权限已关闭").assertIsDisplayed()

        composeRule.onNodeWithTag("permissionWarning").performClick()
        assertTrue("应触发去开启权限的回调", clicked)
    }

    @Test
    fun 已授权未连接时显示服务状态() {
        composeRule.setContent {
            AIAccountingTheme {
                HomeScreen(
                    state = HomeUiState(),
                    notificationPermissionMissing = true,
                    notificationDisconnected = true,
                    accessibilityMissing = true,
                    accessibilityDisconnected = true,
                )
            }
        }
        composeRule.onNodeWithText("通知监听未连接").assertIsDisplayed()
        composeRule.onNodeWithText("无障碍服务未连接").assertIsDisplayed()
    }

    @Test
    fun 权限正常时不显示红条() {
        content(missing = false)

        composeRule.onNodeWithTag("permissionWarning").assertDoesNotExist()
    }

    @Test
    fun 无障碍没开时也提示并能跳转() {
        var clicked = false
        composeRule.setContent {
            AIAccountingTheme {
                HomeScreen(
                    state = HomeUiState(),
                    accessibilityMissing = true,
                    onOpenAccessibility = { clicked = true },
                )
            }
        }

        composeRule.onNodeWithTag("accessibilityWarning").assertIsDisplayed()
        composeRule.onNodeWithText("无障碍服务未开启").assertIsDisplayed()
        composeRule.onNodeWithTag("accessibilityWarning").performClick()
        assertTrue(clicked)
    }
}
