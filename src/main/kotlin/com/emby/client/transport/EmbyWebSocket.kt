package com.emby.client.transport

import com.emby.client.model.WebSocketMessage
import com.emby.client.model.WebSocketOutbound
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.*

/**
 * WebSocket transport for the Emby Server.
 *
 * Connects to ws://{host}/embywebsocket?api_key={token}&deviceId={id}
 * and exposes incoming messages as a Kotlin Flow.
 *
 * After connecting, sends SessionsStart to subscribe to session events.
 */
class EmbyWebSocket(
    private val wsUrl: String
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val client = OkHttpClient.Builder()
        .build()

    private var webSocket: WebSocket? = null
    private val _messages = MutableSharedFlow<WebSocketMessage>(replay = 0, extraBufferCapacity = 64)
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)

    /** Incoming messages from the server. */
    val messages: SharedFlow<WebSocketMessage> = _messages.asSharedFlow()

    /** Current connection state. */
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    enum class ConnectionState {
        DISCONNECTED, CONNECTING, CONNECTED, FAILED
    }

    /**
     * Open the WebSocket connection.
     * After handshake, sends SessionsStart to begin receiving session events.
     */
    fun connect() {
        _connectionState.value = ConnectionState.CONNECTING
        val request = Request.Builder().url(wsUrl).build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _connectionState.value = ConnectionState.CONNECTED
                println("[WS] Connected to $wsUrl")

                // Subscribe to session events (interval 0ms, initial delay 1000ms)
                val subscribeMsg = WebSocketOutbound(
                    messageType = "SessionsStart",
                    data = "0,1000"
                )
                val payload = json.encodeToString(subscribeMsg)
                webSocket.send(payload)
                println("[WS] Sent SessionsStart subscription")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val msg = json.decodeFromString<WebSocketMessage>(text)
                    _messages.tryEmit(msg)
                } catch (e: Exception) {
                    println("[WS] Failed to parse message: ${e.message}")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                println("[WS] Closing: $code $reason")
                webSocket.close(1000, null)
                _connectionState.value = ConnectionState.DISCONNECTED
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                println("[WS] Closed: $code $reason")
                _connectionState.value = ConnectionState.DISCONNECTED
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                println("[WS] Failure: ${t.message}")
                _connectionState.value = ConnectionState.FAILED
            }
        })
    }

    /**
     * Send a raw JSON message on the WebSocket.
     */
    fun send(messageType: String, data: String = "") {
        val msg = WebSocketOutbound(messageType, data)
        val payload = json.encodeToString(msg)
        webSocket?.send(payload)
    }

    /**
     * Disconnect the WebSocket.
     */
    fun disconnect() {
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
        _connectionState.value = ConnectionState.DISCONNECTED
    }

    fun close() {
        disconnect()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
