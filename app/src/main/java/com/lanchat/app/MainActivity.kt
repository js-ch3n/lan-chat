package com.lanchat.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.rememberNavController
import com.lanchat.app.client.ClientViewModel
import com.lanchat.app.host.HostViewModel
import com.lanchat.app.ui.LanChatNavHost
import com.lanchat.app.ui.theme.LanChatTheme

class MainActivity : ComponentActivity() {

    /** 每次需要打开主机页（来自通知点击）时递增 */
    private var openHostSignal = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(EXTRA_OPEN_HOST, false) == true) {
            openHostSignal.intValue++
        }
        val container = (application as LanChatApp).container
        setContent {
            LanChatTheme {
                val clientViewModel: ClientViewModel = viewModel(factory = ClientViewModel.factory(container.settings))
                val hostViewModel: HostViewModel = viewModel(factory = HostViewModel.factory(container, application))
                val signal by openHostSignal
                LanChatNavHost(
                    navController = rememberNavController(),
                    clientViewModel = clientViewModel,
                    hostViewModel = hostViewModel,
                    openHostSignal = signal,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_HOST, false)) {
            openHostSignal.intValue++
        }
    }

    companion object {
        const val EXTRA_OPEN_HOST = "open_host"
    }
}
