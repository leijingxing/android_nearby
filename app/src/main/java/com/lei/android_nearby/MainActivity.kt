package com.lei.android_nearby

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SignalCellularAlt
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import android.location.LocationManager
import android.net.Uri
import android.bluetooth.BluetoothAdapter
import com.lei.android_nearby.ui.ChatMessage
import com.lei.android_nearby.ui.ChatScreen
import com.lei.android_nearby.ui.theme.Android_nearbyTheme
import com.lei.android_nearby.permissions.NearbyPermissions
import com.lei.android_nearby.protocol.AssembledMessage
import com.lei.android_nearby.protocol.MessageAssembler
import com.lei.android_nearby.protocol.MessageChunker
import com.lei.android_nearby.protocol.MessageParser
import com.lei.android_nearby.wifidirect.WifiDirectManager
import com.lei.android_nearby.ble.BleMeshManager
import com.lei.android_nearby.service.NearbyForegroundService
import android.provider.Settings

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            Android_nearbyTheme {
                Scaffold(containerColor = MaterialTheme.colorScheme.background) { innerPadding ->
                    val context = LocalContext.current
                    var currentScreen by rememberSaveable { mutableStateOf(AppScreen.Home) }
                    var sessionStatus by rememberSaveable { mutableStateOf("会话：未启动") }
                    var roleStatus by rememberSaveable { mutableStateOf("角色：节点") }
                    var connectionStatus by rememberSaveable { mutableStateOf("连接数：0") }
                    val chatMessages = remember { mutableStateListOf<ChatMessage>() }
                    val messageParser = remember { MessageParser() }
                    val messageAssembler = remember { MessageAssembler() }
                    val messageChunker = remember { MessageChunker() }
                    val wifiDirectManager = remember { WifiDirectManager(context) }
                    val bleMeshManager = remember { BleMeshManager(context) }
                    var pendingFileToSend by remember { mutableStateOf<PendingFile?>(null) }

                    // 收到 P2P 原始字节分片时，解析并重组为完整消息（文件通道）
                    fun handleIncomingChunk(bytes: ByteArray) {
                        val packet = messageParser.parse(bytes) ?: return
                        val assembled = messageAssembler.offer(packet) ?: return
                        when (assembled) {
                            is AssembledMessage.Text -> {
                                chatMessages.add(
                                    ChatMessage(
                                        senderName = assembled.senderId,
                                        content = assembled.text,
                                        isMine = false,
                                        timeLabel = "刚刚"
                                    )
                                )
                            }
                            is AssembledMessage.FileMetadata -> {
                                // 收到文件元信息后，准备建立 Wi-Fi P2P 通道
                                wifiDirectManager.startDiscovering(getDeviceId(context))
                                sessionStatus = "准备接收文件"
                            }
                            is AssembledMessage.File -> {
                                val savedPath = saveReceivedFile(context, assembled)
                                val fileName = assembled.meta?.fileName ?: "未知文件"
                                val display = if (savedPath == null) {
                                    "收到文件：$fileName（保存失败）"
                                } else {
                                    "收到文件：$fileName（已保存）"
                                }
                                chatMessages.add(
                                    ChatMessage(
                                        senderName = assembled.senderId,
                                        content = display,
                                        isMine = false,
                                        timeLabel = "刚刚",
                                        isFile = savedPath != null,
                                        filePath = savedPath,
                                        mime = assembled.meta?.mime
                                    )
                                )
                            }
                            else -> Unit
                        }
                    }

                    // 请求权限回调：权限齐全后启动前台服务
                    val permissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) { result ->
                        val allGranted = result.values.all { it }
                        if (allGranted) {
                            NearbyForegroundService.start(context)
                            sessionStatus = "蓝牙 Mesh 已启动，正在发现附近设备"
                            roleStatus = "角色：节点"
                            connectionStatus = "邻居数：0"
                            bleMeshManager.start()
                            currentScreen = AppScreen.Chat
                        } else {
                            Toast.makeText(context, "权限不足，无法启动离网会话", Toast.LENGTH_SHORT).show()
                        }
                    }

                    // 触发权限检查与会话启动
                    fun requestSession() {
                        if (NearbyPermissions.needsLocationToggle() && !isLocationEnabled(context)) {
                            Toast.makeText(context, "请先打开系统定位开关", Toast.LENGTH_SHORT).show()
                            return
                        }
                        if (!isBluetoothEnabled()) {
                            Toast.makeText(context, "请先打开蓝牙", Toast.LENGTH_SHORT).show()
                            return
                        }
                        val permissions = NearbyPermissions.runtimePermissions()
                        permissionLauncher.launch(permissions.toTypedArray())
                    }

                    // 文件选择器：选择后读取字节并生成分片
                    val filePickerLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.GetContent()
                    ) { uri ->
                        if (uri == null) return@rememberLauncherForActivityResult
                        val fileInfo = readFileBytes(context, uri)
                        if (fileInfo == null) {
                            Toast.makeText(context, "读取文件失败", Toast.LENGTH_SHORT).show()
                            return@rememberLauncherForActivityResult
                        }

                        val (fileName, mime, bytes) = fileInfo
                        val (msgId, metaChunks) = messageChunker.chunkFileMeta(
                            senderId = "我",
                            fileName = fileName,
                            fileSize = bytes.size.toLong(),
                            mime = mime
                        )

                        // 先通过 BLE Mesh 广播文件元信息，再通过 Wi-Fi P2P 传文件分片
                        bleMeshManager.broadcastFileMeta(
                            fileName = fileName,
                            msgId = msgId.hashCode(),
                            senderId = getDeviceId(context)
                        )
                        pendingFileToSend = PendingFile(
                            fileName = fileName,
                            mime = mime,
                            bytes = bytes,
                            msgId = msgId
                        )
                        wifiDirectManager.startHosting(getDeviceId(context))
                        chatMessages.add(
                            ChatMessage(
                                senderName = "我",
                                content = "已发送文件：$fileName",
                                isMine = true,
                                timeLabel = "刚刚",
                                isFile = false
                            )
                        )

                        // 预留：接入 Nearby 后在接收回调中调用 handleIncomingChunk
                    }

                    when (currentScreen) {
                        AppScreen.Home -> {
                            BusinessHomeScreen(
                                modifier = Modifier.padding(innerPadding),
                                sessionStatus = sessionStatus,
                                roleStatus = roleStatus,
                                connectionStatus = connectionStatus,
                                onStartSession = { requestSession() }
                            )
                        }
                        AppScreen.Chat -> {
                            BackHandler {
                                currentScreen = AppScreen.Home
                            }
                            ChatScreen(
                                modifier = Modifier.padding(innerPadding),
                                sessionStatus = sessionStatus,
                                roleStatus = roleStatus,
                                connectionStatus = connectionStatus,
                                isScanning = connectionStatus.startsWith("邻居数：0"),
                                messages = chatMessages,
                                onBack = { currentScreen = AppScreen.Home },
                                onStopSession = {
                                    NearbyForegroundService.stop(context)
                                    wifiDirectManager.stopAll()
                                    bleMeshManager.stop()
                                    sessionStatus = "会话：已结束"
                                    roleStatus = "角色：节点"
                                    currentScreen = AppScreen.Home
                                },
                                onSendMessage = { text ->
                                    val trimmed = text.trim()
                                    if (trimmed.isNotEmpty()) {
                                        bleMeshManager.broadcastText(trimmed, getDeviceId(context))
                                        chatMessages.add(
                                            ChatMessage(
                                                senderName = "我",
                                                content = trimmed,
                                                isMine = true,
                                                timeLabel = "刚刚"
                                            )
                                        )
                                    }
                                },
                                onAttachFile = {
                                    filePickerLauncher.launch("*/*")
                                },
                                onOpenFile = { message ->
                                    if (message.filePath == null) {
                                        Toast.makeText(context, "文件路径无效", Toast.LENGTH_SHORT).show()
                                        return@ChatScreen
                                    }
                                    openFile(context, message.filePath, message.mime)
                                }
                            )
                        }
                    }

                    // 同步 Mesh/Wi-Fi P2P 回调并在退出时清理
                    DisposableEffect(Unit) {
                        wifiDirectManager.registerReceiver()
                        wifiDirectManager.listener = object : WifiDirectManager.Listener {
                            override fun onIncomingChunk(bytes: ByteArray) {
                                handleIncomingChunk(bytes)
                            }

                            override fun onStatus(message: String) {
                                sessionStatus = message
                            }

                            override fun onConnectionChanged(count: Int, roleLabel: String) {
                                connectionStatus = "P2P连接数：$count"
                                roleStatus = "角色：节点"
                                val pending = pendingFileToSend
                                if (pending != null && count > 0) {
                                    val metaChunks = messageChunker.chunkFileMeta(
                                        senderId = "我",
                                        msgId = pending.msgId,
                                        fileName = pending.fileName,
                                        fileSize = pending.bytes.size.toLong(),
                                        mime = pending.mime
                                    )
                                    val fileChunks = messageChunker.chunkFilePayload(
                                        bytes = pending.bytes,
                                        senderId = "我",
                                        msgId = pending.msgId,
                                        fileName = pending.fileName,
                                        fileSize = pending.bytes.size.toLong(),
                                        mime = pending.mime
                                    )
                                    wifiDirectManager.sendChunks(metaChunks)
                                    wifiDirectManager.sendChunks(fileChunks)
                                    pendingFileToSend = null
                                    sessionStatus = "文件传输完成"
                                }
                            }

                            override fun onError(message: String) {
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                        bleMeshManager.listener = object : BleMeshManager.Listener {
                            override fun onTextMessage(sender: String, text: String, msgId: Int) {
                                chatMessages.add(
                                    ChatMessage(
                                        senderName = sender,
                                        content = text,
                                        isMine = false,
                                        timeLabel = "刚刚"
                                    )
                                )
                            }

                            override fun onFileMeta(msgId: Int, fileName: String, sender: String) {
                                sessionStatus = "收到文件请求：$fileName"
                                wifiDirectManager.startDiscovering(getDeviceId(context))
                            }

                            override fun onNeighborChanged(count: Int) {
                                connectionStatus = "邻居数：$count"
                            }

                            override fun onStatus(message: String) {
                                sessionStatus = message
                            }

                            override fun onError(message: String) {
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                        onDispose {
                            wifiDirectManager.listener = null
                            wifiDirectManager.unregisterReceiver()
                            bleMeshManager.listener = null
                        }
                    }
                }
            }
        }
    }
}

// 主界面当前页面
private enum class AppScreen {
    Home,
    Chat
}

// 检查系统定位是否开启（Android 11 及以下必需）
private fun isLocationEnabled(context: android.content.Context): Boolean {
    val manager = context.getSystemService(LocationManager::class.java)
    return manager?.isLocationEnabled == true
}

// 检查蓝牙是否开启
private fun isBluetoothEnabled(): Boolean {
    return BluetoothAdapter.getDefaultAdapter()?.isEnabled == true
}

// 获取设备标识，用于 Mesh 设备号
private fun getDeviceId(context: android.content.Context): String {
    return Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ANDROID_ID
    ) ?: "unknown"
}

// 读取文件字节，并返回文件名与 MIME
private fun readFileBytes(
    context: android.content.Context,
    uri: Uri
): Triple<String, String?, ByteArray>? {
    return try {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)
        val name = uri.lastPathSegment?.substringAfterLast("/") ?: "未知文件"
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        Triple(name, mime, bytes)
    } catch (_: Exception) {
        null
    }
}

// 保存收到的文件到应用目录
private fun saveReceivedFile(
    context: android.content.Context,
    fileMessage: AssembledMessage.File
): String? {
    return try {
        val dir = java.io.File(context.filesDir, "nearby_files")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val fileName = fileMessage.meta?.fileName ?: "file_${fileMessage.msgId}"
        val target = java.io.File(dir, fileName)
        target.writeBytes(fileMessage.payload)
        target.absolutePath
    } catch (_: Exception) {
        null
    }
}

// 打开本地文件（使用 FileProvider）
private fun openFile(context: android.content.Context, path: String, mime: String?) {
    try {
        val file = java.io.File(path)
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime ?: "*/*")
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        Toast.makeText(context, "无法打开文件", Toast.LENGTH_SHORT).show()
    }
}

// 待发送/待接收文件
private data class PendingFile(
    val fileName: String,
    val mime: String?,
    val bytes: ByteArray,
    val msgId: String
)

@Composable
fun BusinessHomeScreen(
    modifier: Modifier = Modifier,
    sessionStatus: String = "会话：未启动",
    roleStatus: String = "角色：节点",
    connectionStatus: String = "连接数：0",
    onStartSession: () -> Unit = {}
) {
    // 渐变背景，提升商务质感
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.background,
            MaterialTheme.colorScheme.surfaceVariant
        ),
        start = Offset.Zero,
        end = Offset(0f, 1600f)
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(gradient)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // 头部品牌与状态
            HeaderSection()
            // 连接与角色状态
            StatusSection(
                sessionStatus = sessionStatus,
                roleStatus = roleStatus,
                connectionStatus = connectionStatus
            )
            // 主要操作入口
            ActionSection(
                onStartSession = onStartSession
            )
            // 运行态概览
            SnapshotSection()
        }
    }
}

@Composable
private fun HeaderSection() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = CircleShape,
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Outlined.Work,
                    contentDescription = "矿山离网通讯",
                    tint = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "矿山离网通讯",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "地下场景的离网协同与保障通信",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        StatusPill(
            label = "安全 P2P",
            accent = MaterialTheme.colorScheme.tertiary,
            icon = Icons.Outlined.Security
        )
    }
}

@Composable
private fun StatusSection(
    sessionStatus: String,
    roleStatus: String,
    connectionStatus: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StatusPill(
            label = sessionStatus,
            accent = MaterialTheme.colorScheme.primary,
            icon = Icons.Outlined.WifiTethering,
            modifier = Modifier.weight(1f)
        )
        StatusPill(
            label = roleStatus,
            accent = MaterialTheme.colorScheme.secondary,
            icon = Icons.Outlined.Hub,
            modifier = Modifier.weight(1f)
        )
        StatusPill(
            label = connectionStatus,
            accent = MaterialTheme.colorScheme.primary,
            icon = Icons.Outlined.SignalCellularAlt,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ActionSection(
    onStartSession: () -> Unit
) {
    SectionCard(title = "启动会话", subtitle = "系统将自动发现附近设备并开始转发消息。") {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onStartSession,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Outlined.SignalCellularAlt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(text = "启动应急网络", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun SnapshotSection() {
    SectionCard(title = "网络概览", subtitle = "实时网络健康度与容量。") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            MetricItem(label = "设备数", value = "最多 5", modifier = Modifier.weight(1f))
            MetricItem(label = "延迟", value = "低", modifier = Modifier.weight(1f))
            MetricItem(label = "稳定度", value = "92%", modifier = Modifier.weight(1f))
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "连接稳定度",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = 0.92f,
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
        )
        Text(
            text = "各端点信号一致性良好",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
    }
}

@Composable
private fun SectionCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            content()
        }
    }
}

@Composable
private fun StatusPill(
    label: String,
    accent: androidx.compose.ui.graphics.Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun MetricItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label.uppercase(),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.alpha(0.8f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Preview(showBackground = true)
@Composable
fun HomePreview() {
    Android_nearbyTheme {
        BusinessHomeScreen()
    }
}
