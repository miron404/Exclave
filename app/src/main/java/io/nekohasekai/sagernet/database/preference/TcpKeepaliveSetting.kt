package io.nekohasekai.sagernet.database.preference

import io.nekohasekai.sagernet.Key

enum class TcpKeepaliveSetting(val key: String, val defaultSeconds: Int, val range: IntRange) {
    LocalTcpKeepaliveIdle(Key.LOCAL_TCP_KEEPALIVE_IDLE, 75, 15..240),
    LocalTcpKeepaliveInterval(Key.LOCAL_TCP_KEEPALIVE_INTERVAL, 15, 5..120),
    OutboundTcpKeepaliveIdle(Key.OUTBOUND_TCP_KEEPALIVE_IDLE, 240, 15..3600),
    OutboundTcpKeepaliveInterval(Key.OUTBOUND_TCP_KEEPALIVE_INTERVAL, 15, 5..120);

    fun parse(text: String?): Int? = text?.toIntOrNull()?.takeIf { it in range }
}
