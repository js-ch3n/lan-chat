package com.lanchat.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lanchat.app.client.ClientNav
import com.lanchat.app.client.ClientViewModel
import com.lanchat.app.host.HostViewModel
import com.lanchat.app.ui.client.ChatScreen
import com.lanchat.app.ui.client.ClientSetupScreen
import com.lanchat.app.ui.client.RoomListScreen
import com.lanchat.app.ui.home.HomeScreen
import com.lanchat.app.ui.host.HostScreen

object Routes {
    const val HOME = "home"
    const val HOST = "host"
    const val CLIENT_SETUP = "client/setup"
    const val CLIENT_ROOMS = "client/rooms"
    const val CLIENT_CHAT = "client/chat/{roomId}"
    fun chat(roomId: Long) = "client/chat/$roomId"
}

@Composable
fun LanChatNavHost(
    navController: NavHostController = rememberNavController(),
    clientViewModel: ClientViewModel,
    hostViewModel: HostViewModel,
    openHostSignal: Int,
) {
    // 主机通知点击 -> 打开主机页
    LaunchedEffect(openHostSignal) {
        if (openHostSignal > 0) {
            navController.navigate(Routes.HOST) { launchSingleTop = true }
        }
    }
    // 客户端 ViewModel 发出的导航事件
    LaunchedEffect(Unit) {
        clientViewModel.navigation.collect { nav ->
            when (nav) {
                ClientNav.ToSetup -> {
                    val popped = navController.popBackStack(Routes.CLIENT_SETUP, inclusive = false)
                    if (!popped) navController.navigate(Routes.CLIENT_SETUP) { launchSingleTop = true }
                }
                ClientNav.ToRooms -> navController.navigate(Routes.CLIENT_ROOMS) { launchSingleTop = true }
                is ClientNav.ToChat -> navController.navigate(Routes.chat(nav.roomId)) { launchSingleTop = true }
            }
        }
    }

    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onHost = { navController.navigate(Routes.HOST) { launchSingleTop = true } },
                onClient = { navController.navigate(Routes.CLIENT_SETUP) { launchSingleTop = true } },
            )
        }
        composable(Routes.HOST) {
            HostScreen(
                vm = hostViewModel,
                onJoinLocal = { url ->
                    clientViewModel.prefillAddress(url)
                    navController.navigate(Routes.CLIENT_SETUP) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.CLIENT_SETUP) {
            ClientSetupScreen(
                vm = clientViewModel,
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.CLIENT_ROOMS) {
            RoomListScreen(
                vm = clientViewModel,
                onBackToSetup = {
                    // 断开并返回服务器配置页（导航由 ViewModel 的 ToSetup 事件完成）
                    clientViewModel.disconnect()
                },
            )
        }
        composable(
            Routes.CLIENT_CHAT,
            arguments = listOf(navArgument("roomId") { type = NavType.LongType }),
        ) {
            ChatScreen(
                vm = clientViewModel,
                onBack = {
                    clientViewModel.leaveRoom()
                    navController.popBackStack()
                },
            )
        }
    }
}
