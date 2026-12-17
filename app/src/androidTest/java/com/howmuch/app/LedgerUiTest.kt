package com.howmuch.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.howmuch.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test

class LedgerUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun calendarAndSearchScope() {
        compose.waitUntil(15000) { compose.onAllNodesWithText("流水").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("流水").performClick()
        compose.onNodeWithContentDescription("收支日历").performClick()
        compose.onNodeWithText("实际收支 ▾").assertExists()
        compose.onNodeWithContentDescription("上个月").performClick()
        compose.onNodeWithContentDescription("流水列表").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("A1")
        compose.onNodeWithText("全部历史 ▾").performClick()
        compose.onNodeWithText("当前范围 ▾").assertExists()
        compose.onNodeWithContentDescription("退出搜索").performClick()
        compose.onNodeWithContentDescription("时间和组合筛选").performClick()
        compose.onNodeWithText("筛选流水").assertExists()
    }

    @Test fun storagePageShowsUsageAndStartsDisabled() {
        compose.waitUntil(15000) { compose.onAllNodesWithContentDescription("设置与运维").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("设置与运维").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("备份与存储"))
        compose.onNodeWithText("备份与存储").performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("自动加密备份"))
        compose.waitUntil(15000) { compose.onAllNodesWithText("数据库文件").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("未启用").assertExists()
        compose.onNodeWithText("仅本机").assertIsNotEnabled()
        compose.onNodeWithText("本机与目录").assertIsNotEnabled()
        compose.onNodeWithText("设备可用空间").assertExists()
    }
}
