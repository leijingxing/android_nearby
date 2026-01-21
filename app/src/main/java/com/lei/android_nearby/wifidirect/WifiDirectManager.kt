package com.lei.android_nearby.wifidirect

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.NetworkInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

// Wi-Fi Direct 连接管理器：负责组网、发现、连接与 Socket 收发
class WifiDirectManager(
    private val context: Context
) {
    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel = manager.initialize(context, context.mainLooper, null)
    private val executor = Executors.newCachedThreadPool()

    private val connectedClients = CopyOnWriteArrayList<SocketConnection>()
    private var clientConnection: SocketConnection? = null
    private var serverSocket: ServerSocket? = null
    private var localName: String = "未知设备"
    private var role: Role = Role.IDLE
    private var isConnecting = false
    private var receiverRegistered = false

    var listener: Listener? = null

    // 注册 Wi-Fi Direct 广播接收器
    fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        context.registerReceiver(receiver, filter)
        receiverRegistered = true
    }

    // 反注册广播接收器
    fun unregisterReceiver() {
        if (!receiverRegistered) return
        context.unregisterReceiver(receiver)
        receiverRegistered = false
    }

    // 启动主机：创建 P2P 组
    fun startHosting(name: String) {
        localName = name
        role = Role.HOST
        manager.createGroup(channel, actionListener("主机组创建成功", "主机组创建失败"))
        listener?.onConnectionChanged(connectedClients.size, "主机")
    }

    // 启动客户端：发现并连接主机
    fun startDiscovering(name: String) {
        localName = name
        role = Role.CLIENT
        manager.discoverPeers(channel, actionListener("开始搜索附近主机", "搜索附近主机失败"))
        listener?.onConnectionChanged(0, "客户端")
    }

    // 发送分片列表
    fun sendChunks(chunks: List<ByteArray>) {
        if (chunks.isEmpty()) return
        if (role == Role.HOST) {
            if (connectedClients.isEmpty()) {
                listener?.onError("暂无客户端连接")
                return
            }
            for (conn in connectedClients) {
                conn.sendFrames(chunks)
            }
        } else {
            val conn = clientConnection
            if (conn == null) {
                listener?.onError("未连接主机，无法发送")
                return
            }
            conn.sendFrames(chunks)
        }
    }

    // 停止会话：断开连接、移除组、清理资源
    fun stopAll() {
        for (conn in connectedClients) {
            conn.close()
        }
        connectedClients.clear()
        clientConnection?.close()
        clientConnection = null
        serverSocket?.closeQuietly()
        serverSocket = null
        manager.removeGroup(channel, actionListener("已移除组", "移除组失败"))
        role = Role.IDLE
        isConnecting = false
        listener?.onStatus("会话已结束")
        listener?.onConnectionChanged(0, "空闲")
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    if (state == WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                        listener?.onStatus("Wi-Fi Direct 已开启")
                    } else {
                        listener?.onError("Wi-Fi Direct 未开启")
                    }
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    if (role != Role.CLIENT) return
                    if (isConnecting || clientConnection != null) return
                    manager.requestPeers(channel) { peers ->
                        val device = peers.deviceList.firstOrNull()
                        if (device != null) {
                            connectToDevice(device)
                        }
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    val networkInfo = intent.getParcelableExtra<NetworkInfo>(
                        WifiP2pManager.EXTRA_NETWORK_INFO
                    )
                    if (networkInfo?.isConnected == true) {
                        manager.requestConnectionInfo(channel) { info ->
                            handleConnectionInfo(info)
                        }
                    }
                }
            }
        }
    }

    // 连接指定设备
    private fun connectToDevice(device: WifiP2pDevice) {
        isConnecting = true
        val config = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
        }
        manager.connect(channel, config, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener?.onStatus("正在连接主机")
            }

            override fun onFailure(reason: Int) {
                isConnecting = false
                listener?.onError("连接主机失败")
            }
        })
    }

    // 处理连接信息并建立 Socket
    private fun handleConnectionInfo(info: WifiP2pInfo) {
        if (!info.groupFormed) return
        if (info.isGroupOwner) {
            startServer()
            listener?.onStatus("主机已组网")
            listener?.onConnectionChanged(connectedClients.size, "主机")
        } else {
            startClient(info.groupOwnerAddress.hostAddress ?: return)
            listener?.onStatus("已加入主机")
            listener?.onConnectionChanged(1, "客户端")
            manager.stopPeerDiscovery(channel, actionListener("已停止搜索", "停止搜索失败"))
        }
    }

    // 主机开启 ServerSocket 监听
    private fun startServer() {
        if (serverSocket != null) return
        executor.execute {
            try {
                val server = ServerSocket(SOCKET_PORT)
                serverSocket = server
                while (!server.isClosed) {
                    val socket = server.accept()
                    val conn = SocketConnection(socket)
                    connectedClients.add(conn)
                    listener?.onConnectionChanged(connectedClients.size, "主机")
                    conn.startReadLoop(onFrame = { bytes ->
                        // 主机收到分片后转发给其他客户端
                        for (other in connectedClients) {
                            if (other != conn) {
                                other.sendFrames(listOf(bytes))
                            }
                        }
                        listener?.onIncomingChunk(bytes)
                    }, onClosed = {
                        connectedClients.remove(conn)
                        listener?.onConnectionChanged(connectedClients.size, "主机")
                    })
                }
            } catch (_: Exception) {
                listener?.onError("主机监听失败")
            }
        }
    }

    // 客户端连接主机
    private fun startClient(host: String) {
        if (clientConnection != null) return
        executor.execute {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(host, SOCKET_PORT), SOCKET_TIMEOUT_MS)
                val conn = SocketConnection(socket)
                clientConnection = conn
                isConnecting = false
                conn.startReadLoop(onFrame = { bytes ->
                    listener?.onIncomingChunk(bytes)
                }, onClosed = {
                    clientConnection = null
                    isConnecting = false
                    listener?.onStatus("与主机断开，尝试重连")
                    manager.discoverPeers(channel, actionListener("重新搜索主机", "重连失败"))
                })
            } catch (_: Exception) {
                isConnecting = false
                listener?.onError("连接主机失败")
            }
        }
    }

    private fun actionListener(success: String, failure: String): WifiP2pManager.ActionListener {
        return object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                listener?.onStatus(success)
            }

            override fun onFailure(reason: Int) {
                listener?.onError(failure)
            }
        }
    }

    interface Listener {
        // 收到原始分片
        fun onIncomingChunk(bytes: ByteArray)

        // 状态提示
        fun onStatus(message: String)

        // 连接变化回调
        fun onConnectionChanged(count: Int, roleLabel: String)

        // 错误提示
        fun onError(message: String)
    }

    private enum class Role {
        HOST,
        CLIENT,
        IDLE
    }

    companion object {
        private const val SOCKET_PORT = 8988
        private const val SOCKET_TIMEOUT_MS = 6000
    }
}

// Socket 连接封装
private class SocketConnection(
    private val socket: Socket
) {
    private val input = DataInputStream(socket.getInputStream())
    private val output = DataOutputStream(socket.getOutputStream())
    private val lock = Any()

    // 发送多帧数据
    fun sendFrames(frames: List<ByteArray>) {
        synchronized(lock) {
            try {
                for (frame in frames) {
                    output.writeInt(frame.size)
                    output.write(frame)
                }
                output.flush()
            } catch (_: Exception) {
                close()
            }
        }
    }

    // 启动读循环
    fun startReadLoop(onFrame: (ByteArray) -> Unit, onClosed: () -> Unit) {
        Thread {
            try {
                while (!socket.isClosed) {
                    val length = input.readInt()
                    if (length <= 0) continue
                    val bytes = ByteArray(length)
                    input.readFully(bytes)
                    onFrame(bytes)
                }
            } catch (_: Exception) {
                close()
                onClosed()
            }
        }.start()
    }

    fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}

private fun ServerSocket.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
    }
}
