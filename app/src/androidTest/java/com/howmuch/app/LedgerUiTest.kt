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
}
