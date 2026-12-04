package com.lanchat.app.ui.client

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lanchat.app.R
import com.lanchat.app.client.ChatItem
import com.lanchat.app.client.ChatMessage
import com.lanchat.app.client.ClientViewModel
import com.lanchat.app.client.ConnectionState
import com.lanchat.app.client.MessageStatus
import com.lanchat.app.model.WsUser
import com.lanchat.app.util.ImageCompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: ClientViewModel,
    onBack: () -> Unit,
) {
    val state by vm.ui.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    var showUsers by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val imageReadFailed = stringResource(R.string.client_image_read_failed)

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val bytes = withContext(Dispatchers.IO) { ImageCompressor.fromUri(context, uri) }
                if (bytes != null) vm.sendImage(bytes) else snackbar.showSnackbar(imageReadFailed)
            }
        }
    }

    BackHandler(onBack = onBack)

    val atBottom by remember { derivedStateOf { !listState.canScrollForward } }
    LaunchedEffect(state.messages.size, state.currentRoom?.id) {
        if (state.messages.isNotEmpty() && atBottom) {
            listState.scrollToItem(state.messages.size - 1)
        }
    }
    LaunchedEffect(Unit) {
        snapshotFlow { state.error }.filterNotNull().collect { message ->
            vm.clearError()
            snackbar.showSnackbar(message)
        }
    }

    fun submit() {
        val text = input
        if (text.isBlank()) return
        vm.sendMessage(text)
        input = ""
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(state.currentRoom?.name ?: "", fontWeight = FontWeight.SemiBold)
                        Text(
                            connectionSubtitle(state.connection, state.onlineUsers.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = when (state.connection) {
                                is ConnectionState.Reconnecting, is ConnectionState.Failed -> MaterialTheme.colorScheme.error
                                ConnectionState.Connected -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back))
                    }
                },
                actions = {
                    IconButton(onClick = { showUsers = true }) {
                        BadgedBox(
                            badge = {
                                if (state.onlineUsers.isNotEmpty()) {
                                    Badge { Text(state.onlineUsers.size.toString()) }
                                }
                            },
                        ) {
                            Icon(Icons.Filled.Group, contentDescription = stringResource(R.string.client_online_users))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column(modifier = Modifier.imePadding()) {
                if (state.connection is ConnectionState.Reconnecting) {
                    val roomId = state.currentRoom?.id
                    ReconnectBanner(
                        reconnecting = state.connection as ConnectionState.Reconnecting,
                        onRetry = { if (roomId != null) vm.retryConnect() },
                    )
                }
                InputBar(
                    value = input,
                    onValueChange = { input = it },
                    onSend = ::submit,
                    onPickImage = { pickImage.launch("image/*") },
                    uploading = state.isUploadingImage,
                    enabled = state.currentRoom != null,
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (state.hasEarlier) {
                    item(key = "earlier") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = vm::loadEarlier, enabled = !state.isLoadingEarlier) {
                                Text(
                                    if (state.isLoadingEarlier) stringResource(R.string.client_loading)
                                    else stringResource(R.string.client_load_earlier)
                                )
                            }
                        }
                    }
                }
                items(state.messages, key = { it.key }) { item ->
                    when (item) {
                        is ChatItem.System -> SystemMessage(item)
                        is ChatItem.Message -> MessageBubble(
                            message = item.message,
                            mediaBaseUrl = state.mediaBaseUrl,
                            onRetry = { vm.retryMessage(item.message.clientMessageId) },
                        )
                    }
                }
            }
            if (state.connection is ConnectionState.Connecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            }
        }
    }

    if (showUsers) {
        ModalBottomSheet(onDismissRequest = { showUsers = false }) {
            OnlineUsersSheet(users = state.onlineUsers, onDismiss = { showUsers = false })
        }
    }
}

@Composable
private fun connectionSubtitle(connection: ConnectionState, onlineCount: Int): String = when (connection) {
    ConnectionState.Connected -> stringResource(R.string.client_status_connected) + "  ·  " +
        stringResource(R.string.client_room_online, onlineCount)
    ConnectionState.Connecting -> stringResource(R.string.client_status_connecting)
    is ConnectionState.Reconnecting -> stringResource(R.string.client_status_reconnecting, connection.attempt)
    is ConnectionState.Failed -> stringResource(R.string.client_status_failed, connection.reason)
    ConnectionState.Idle -> stringResource(R.string.client_status_idle)
}

@Composable
private fun ReconnectBanner(reconnecting: ConnectionState.Reconnecting, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(12.dp))
            Text(
                stringResource(R.string.client_status_reconnecting, reconnecting.attempt),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            TextButton(onClick = onRetry) { Text(stringResource(R.string.client_action_retry)) }
        }
    }
}

@Composable
private fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onPickImage: () -> Unit,
    uploading: Boolean,
    enabled: Boolean,
) {
    Surface(tonalElevation = 3.dp) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(onClick = onPickImage, enabled = enabled && !uploading) {
                if (uploading) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Filled.Image,
                        contentDescription = stringResource(R.string.client_chat_send_image),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f),
                placeholder = { Text(stringResource(R.string.client_chat_input_hint)) },
                maxLines = 4,
                enabled = enabled,
            )
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onSend, enabled = enabled && value.isNotBlank()) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = stringResource(R.string.client_chat_send),
                    tint = if (value.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SystemMessage(item: ChatItem.System) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                text = item.text,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun MessageBubble(message: ChatMessage, mediaBaseUrl: String, onRetry: () -> Unit) {
    val mine = message.mine
    val alignment = if (mine) Alignment.End else Alignment.Start
    val imageUrl = absoluteImageUrl(mediaBaseUrl, message.imageUrl)
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = alignment) {
        if (!mine) {
            Text(
                message.senderName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 12.dp, bottom = 2.dp),
            )
        }
        Surface(
            color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (mine) 16.dp else 4.dp,
                bottomEnd = if (mine) 4.dp else 16.dp,
            ),
            modifier = Modifier.widthIn(max = 300.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (imageUrl != null) {
                    RemoteImage(
                        url = imageUrl,
                        contentDescription = stringResource(R.string.client_image_message),
                        modifier = Modifier
                            .width(240.dp)
                            .height(180.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    if (message.content.isNotBlank()) Spacer(Modifier.height(6.dp))
                }
                if (message.content.isNotBlank()) {
                    SelectionContainer {
                        Text(message.content, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (mine) {
                        when (message.status) {
                            MessageStatus.Pending -> Text(
                                stringResource(R.string.client_msg_sending),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MessageStatus.Failed -> Text(
                                stringResource(R.string.client_msg_failed) + " · " + stringResource(R.string.client_msg_retry),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clickable(onClick = onRetry),
                            )
                            MessageStatus.Sent -> Unit
                        }
                    }
                    Text(
                        timeFormat.format(Date(message.createdAt * 1000)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun absoluteImageUrl(base: String, path: String?): String? {
    if (path.isNullOrBlank()) return null
    if (path.startsWith("http://") || path.startsWith("https://")) return path
    return base.trimEnd('/') + path
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnlineUsersSheet(users: List<WsUser>, onDismiss: () -> Unit) {
    LazyColumn(modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        item(key = "title") {
            Text(
                stringResource(R.string.client_online_users) + "（${users.size}）",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
        items(users, key = { it.userId }) { user ->
            ListItem(
                headlineContent = { Text(user.nickname) },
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
            )
        }
    }
}
