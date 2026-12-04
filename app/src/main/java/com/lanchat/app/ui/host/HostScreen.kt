package com.lanchat.app.ui.host

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lanchat.app.R
import com.lanchat.app.host.HostUiState
import com.lanchat.app.host.HostViewModel
import com.lanchat.app.server.ServerState
import com.lanchat.app.util.QrCodeGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostScreen(
    vm: HostViewModel,
    onJoinLocal: (String) -> Unit,
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedText = stringResource(R.string.copied_toast)
    var showLogs by remember { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // 无论是否授予通知权限都启动服务（未授权时仅通知不可见）
        vm.start()
    }

    fun startService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.start()
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { state.error }.filterNotNull().collect { message ->
            vm.clearError()
            snackbarHostState.showSnackbar(message)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.host_title)) },
                actions = {
                    IconButton(onClick = { showLogs = !showLogs }) {
                        Icon(Icons.Filled.ReceiptLong, contentDescription = "服务日志")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ServerStatusCard(
                state = state,
                onStart = ::startService,
                onStop = vm::stop,
                onJoinLocal = { onJoinLocal(vm.localJoinUrl()) },
            )
            HotspotCard(state = state, onOpenSettings = { openHotspotSettings(context) })
            AddressCard(
                state = state,
                onSelectIp = vm::selectIp,
                onUseManualIp = vm::setUseManualIp,
                onManualIpChange = vm::onManualIpChange,
                onPortChange = vm::onPortChange,
                onCopied = {
                    scope.launch { snackbarHostState.showSnackbar(copiedText) }
                },
            )
            OnlineUsersCard(onlineUsers = state.onlineUsers)
            if (showLogs) {
                LogCard(state)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 跳转系统热点设置（不尝试未经授权直接开关热点） */
fun openHotspotSettings(context: Context) {
    val candidates = listOf(
        Intent("com.android.settings.TETHER_SETTINGS"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
            // 尝试下一个
        }
    }
}

@Composable
private fun ServerStatusCard(
    state: HostUiState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onJoinLocal: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val serverState = state.serverState
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val (icon, tint, label) = when (serverState) {
                    is ServerState.Running -> Triple(Icons.Filled.WifiTethering, MaterialTheme.colorScheme.primary, stringResource(R.string.host_state_running))
                    is ServerState.Starting -> Triple(Icons.Filled.HourglassTop, MaterialTheme.colorScheme.tertiary, stringResource(R.string.host_state_starting))
                    is ServerState.Stopping -> Triple(Icons.Filled.HourglassTop, MaterialTheme.colorScheme.tertiary, stringResource(R.string.host_state_stopping))
                    is ServerState.Error -> Triple(Icons.Filled.ErrorOutline, MaterialTheme.colorScheme.error, stringResource(R.string.host_state_error))
                    ServerState.Stopped -> Triple(Icons.Filled.Stop, MaterialTheme.colorScheme.onSurfaceVariant, stringResource(R.string.host_state_stopped))
                }
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(32.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val startedAt = (serverState as? ServerState.Running)?.startedAt
                    if (startedAt != null) {
                        val uptime = formatUptime(System.currentTimeMillis() - startedAt)
                        Text(
                            stringResource(R.string.host_uptime, uptime),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (serverState is ServerState.Starting || serverState is ServerState.Stopping) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }

            if (serverState is ServerState.Error) {
                Text(serverState.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            when (serverState) {
                is ServerState.Running -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onStop) {
                            Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.host_action_stop))
                        }
                        FilledTonalButton(onClick = onJoinLocal) {
                            Text(stringResource(R.string.host_action_join_local))
                        }
                    }
                }
                is ServerState.Starting, is ServerState.Stopping -> Unit
                else -> {
                    Button(onClick = onStart, enabled = !state.portError) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.host_action_start))
                    }
                }
            }
        }
    }
}

@Composable
private fun HotspotCard(state: HostUiState, onOpenSettings: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.host_hotspot_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                if (state.hotspotDetected) {
                    stringResource(R.string.host_hotspot_detected, state.detectedInterface)
                } else if (state.candidates.isNotEmpty()) {
                    "未检测到热点特征接口，但发现局域网接口：${state.detectedInterface}"
                } else {
                    stringResource(R.string.host_hotspot_not_detected)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.hotspotDetected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onOpenSettings) {
                Icon(Icons.Filled.WifiTethering, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_open_settings))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun AddressCard(
    state: HostUiState,
    onSelectIp: (String) -> Unit,
    onUseManualIp: (Boolean) -> Unit,
    onManualIpChange: (String) -> Unit,
    onPortChange: (String) -> Unit,
    onCopied: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val context = LocalContext.current
            val clipboard = LocalClipboardManager.current

            Text(stringResource(R.string.host_ip_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                stringResource(R.string.host_server_ip_label, state.port),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.candidates.size > 1) {
                Text(
                    stringResource(R.string.host_ip_candidates, state.candidates.size),
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (candidate in state.candidates) {
                        val selected = !state.useManualIp && candidate.address == state.selectedIp
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectIp(candidate.address) },
                            label = { Text("${candidate.interfaceName} ${candidate.address}") },
                            leadingIcon = if (candidate.likelyHotspot) {
                                { Icon(Icons.Filled.WifiTethering, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else {
                                null
                            },
                        )
                    }
                }
            } else if (state.candidates.size == 1) {
                Text(
                    "${state.candidates.first().interfaceName} · ${state.candidates.first().address}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.host_ip_manual), modifier = Modifier.weight(1f))
                Switch(checked = state.useManualIp, onCheckedChange = onUseManualIp)
            }
            if (state.useManualIp) {
                OutlinedTextField(
                    value = state.manualIp,
                    onValueChange = onManualIpChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.host_ip_manual_hint)) },
                    singleLine = true,
                    isError = state.manualIpError,
                    supportingText = if (state.manualIpError) {
                        { Text("请输入合法的 IPv4 地址") }
                    } else {
                        null
                    },
                )
            }

            OutlinedTextField(
                value = state.portInput,
                onValueChange = onPortChange,
                modifier = Modifier.width(160.dp),
                label = { Text(stringResource(R.string.host_port)) },
                singleLine = true,
                enabled = state.serverState !is ServerState.Running,
                isError = state.portError,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            )

            HorizontalDivider()

            Text(stringResource(R.string.host_access_url), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    state.accessUrl.ifEmpty { "—" },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = FontFamily.Monospace,
                    color = if (state.accessUrl.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                )
                IconButton(
                    enabled = state.accessUrl.isNotEmpty(),
                    onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(state.accessUrl))
                        onCopied()
                    },
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.action_copy))
                }
                IconButton(
                    enabled = state.accessUrl.isNotEmpty(),
                    onClick = { shareUrl(context, state.accessUrl) },
                ) {
                    Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.action_share))
                }
            }

            if (state.accessUrl.isNotEmpty()) {
                val url = "${state.accessUrl}/"
                val qr by produceState<Bitmap?>(initialValue = null, url) {
                    value = withContext(Dispatchers.Default) { QrCodeGenerator.generate(url, 768) }
                }
                qr?.let { bitmap ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "访问地址二维码",
                            modifier = Modifier
                                .size(220.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .background(androidx.compose.ui.graphics.Color.White)
                                .padding(8.dp),
                        )
                        Text(
                            stringResource(R.string.host_qr_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

private fun shareUrl(context: Context, url: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, "$url/  (LAN Chat 局域网聊天室，用浏览器打开或在本 App 中加入)")
    }
    try {
        context.startActivity(Intent.createChooser(send, "分享访问地址").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineUsersCard(onlineUsers: List<com.lanchat.app.model.OnlineUserDto>) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.host_online_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    stringResource(R.string.host_online_count, onlineUsers.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (onlineUsers.isEmpty()) {
                Text(
                    stringResource(R.string.host_online_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (user in onlineUsers) {
                    ListItem(
                        leadingContent = {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    user.nickname.take(1).uppercase(),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        },
                        headlineContent = { Text(user.nickname) },
                        supportingContent = { Text("房间 #${user.roomId}") },
                    )
                }
            }
        }
    }
}

@Composable
private fun LogCard(state: HostUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("服务日志", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (state.logs.isEmpty()) {
                Text("暂无日志", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (line in state.logs.takeLast(30)) {
                val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(line.time))
                Text("$time  ${line.message}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

private fun formatUptime(millis: Long): String {
    val totalSeconds = millis / 1000
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return when {
        h > 0 -> String.format(Locale.getDefault(), "%d 小时 %d 分", h, m)
        m > 0 -> String.format(Locale.getDefault(), "%d 分 %d 秒", m, s)
        else -> String.format(Locale.getDefault(), "%d 秒", s)
    }
}
