package com.m57.hermescontrol.botscreen

import com.m57.hermescontrol.data.remote.OkHttpProvider
import com.m57.hermescontrol.data.remote.ServerEndpoint
import com.m57.hermescontrol.data.ws.DisplayRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.CookieJar
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

internal enum class StreamEnd {
    CONTROL_TAKEN,
    DESKTOP_GONE,
    TICKET_EXPIRED,
    NOT_ALLOWED,
    LOST,
    ;

    val retryWithNewTicket: Boolean get() = this == CONTROL_TAKEN || this == TICKET_EXPIRED

    companion object {
        fun fromCloseCode(code: Int): StreamEnd =
            when (code) {
                4000 -> CONTROL_TAKEN
                4001 -> DESKTOP_GONE
                4401 -> TICKET_EXPIRED
                4403 -> NOT_ALLOWED
                else -> LOST
            }
    }
}

internal interface BotScreenStream {
    val frames: ReceiveChannel<ByteString>
    val ended: StateFlow<StreamEnd?>

    fun send(bytes: ByteString): Boolean

    fun disconnect()

    fun fail()
}

/** Raw RFB only. The short-lived ticket is used for this upgrade and stays out of the renderer. */
internal class NativeBotScreenStream(
    endpoint: ServerEndpoint,
    ticket: String,
) : BotScreenStream {
    private val incoming = Channel<ByteString>(64)
    override val frames: ReceiveChannel<ByteString> = incoming
    private val endState = MutableStateFlow<StreamEnd?>(null)
    override val ended: StateFlow<StreamEnd?> = endState

    private val socket =
        client.newWebSocket(
            Request
                .Builder()
                .url(
                    endpoint
                        .resolve(DisplayRepository.DISPLAY_SOCKET_PATH)
                        .newBuilder()
                        .addQueryParameter("display_ticket", ticket)
                        .build(),
                ).build(),
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    bytes: ByteString,
                ) {
                    // The gateway pumps at most 64 KiB per read. Fail the connection on overflow:
                    // dropping individual frames would corrupt the ordered RFB byte stream.
                    if (bytes.size > MAX_FRAME_SIZE || incoming.trySend(bytes).isFailure) {
                        if (end(StreamEnd.LOST)) webSocket.close(1011, null)
                    }
                }

                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    if (end(StreamEnd.LOST)) webSocket.close(1003, null)
                }

                override fun onClosing(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    end(StreamEnd.fromCloseCode(code))
                    webSocket.close(if (code == 1005) 1011 else code, null)
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    end(if (response?.code == 403) StreamEnd.NOT_ALLOWED else StreamEnd.LOST)
                    response?.body?.close()
                }
            },
        )

    override fun send(bytes: ByteString): Boolean =
        endState.value == null && socket.queueSize() < MAX_QUEUED_OUTPUT && socket.send(bytes)

    override fun disconnect() {
        socket.close(1000, null)
        incoming.cancel()
    }

    override fun fail() {
        if (end(StreamEnd.LOST)) socket.close(1011, null)
    }

    private fun end(reason: StreamEnd): Boolean {
        if (!endState.compareAndSet(null, reason)) return false
        incoming.cancel()
        return true
    }

    companion object {
        private const val MAX_FRAME_SIZE = 64 * 1024
        private const val MAX_QUEUED_OUTPUT = 256 * 1024L

        private val client by lazy {
            OkHttpProvider.websocket
                .newBuilder()
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .build()
        }
    }
}
