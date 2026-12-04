package com.lanchat.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 界面冒烟测试：使用 Robolectric 启动真实的 MainActivity（Compose + Navigation），
 * 验证首页渲染、进入主机页不会崩溃（主题、ViewModel、二维码、网络检测等初始化路径）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainActivitySmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `home screen renders and host screen opens`() {
        composeRule.onNodeWithText("LAN Chat").assertIsDisplayed()
        composeRule.onNodeWithText("完全离线的局域网多人聊天").assertIsDisplayed()
        composeRule.onNodeWithText("创建聊天室").assertIsDisplayed()

        composeRule.onNodeWithText("创建聊天室").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("主机模式").assertIsDisplayed()
        composeRule.onNodeWithText("服务器地址").assertIsDisplayed()
        composeRule.onNodeWithText("启动服务").assertIsDisplayed()
    }

    @Test
    fun `client setup screen renders`() {
        composeRule.onNodeWithText("加入聊天室").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("服务器地址").assertIsDisplayed()
        composeRule.onNodeWithText("昵称").assertIsDisplayed()
        composeRule.onNodeWithText("连接并加入").assertIsDisplayed()
    }
}
