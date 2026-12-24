@file:OptIn(kotlin.js.ExperimentalJsExport::class)

package dev.kerobit.kpeer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlin.js.Json
import kotlin.js.json

/**
 * Small JS-friendly wrapper around [KPeer].
 *
 * - Uses callbacks instead of Flow.
 * - Represents signals as plain JS objects:
 *   - { type: "offer", sdp: "..." }
 *   - { type: "answer", sdp: "..." }
 *   - { type: "end_of_candidates" }
 *   - { type: "ice", candidate: "...", sdpMid: "...", sdpMLineIndex: 0 }
 */
@JsExport
class JsKPeer(
    private val peer: KPeer,
    private val scope: CoroutineScope = MainScope()
) {
    fun onSignal(handler: (Json) -> Unit) {
        peer.onSignal { s -> handler(signalToJson(s)) }
    }

    fun onConnectionState(handler: (String) -> Unit) {
        peer.onConnectionState { st -> handler(st.name.lowercase()) }
    }

    fun onChannel(handler: (JsKChannel) -> Unit) {
        peer.onChannel { ch -> handler(JsKChannel(ch, scope)) }
    }

    fun signal(signal: Json) {
        scope.launch {
            peer.signal(jsonToSignal(signal))
        }
    }

    /**
     * Creates a channel on this peer.
     *
     * The created channel will be delivered via [onChannel]. This method is fire-and-forget.
     */
    fun createChannel(label: String) {
        scope.launch {
            peer.createChannel(KChannelConfig(label = label))
        }
    }

    fun close() {
        peer.close()
    }

    fun dispose() {
        peer.dispose()
    }

    /**
     * Gets stats as a JSON string (portable for JS consumers).
     *
     * Note: this is intentionally callback-based (not suspend) to keep JS interop simple.
     */
    fun getStatsJson(handler: (String) -> Unit) {
        scope.launch {
            val report = peer.getStats()
            handler(statsReportToJson(report))
        }
    }
}

@JsExport
class JsKChannel(
    private val channel: KChannel,
    private val scope: CoroutineScope
) {
    val label: String get() = channel.label

    fun onText(handler: (String) -> Unit) {
        channel.onText(handler)
    }

    fun sendText(text: String): Boolean = channel.send(text)

    fun bufferedAmount(): Long = channel.currentBufferedAmount

    fun close() {
        channel.close()
    }
}

@JsExport
object KPeerJs {
    /**
     * Creates a JS-friendly peer instance.
     *
     * Pass `iceServers` as an array of objects:
     * - { url: "stun:...", username: "...", credential: "..." }
     */
    fun createPeer(
        initiator: Boolean,
        iceServers: Array<dynamic> = emptyArray(),
        flushInterval: Long = 50L,
        maxBatchSize: Int? = null,
    ): JsKPeer {
        val servers = iceServers.mapNotNull { s ->
            val url = (s.url as? String) ?: return@mapNotNull null
            IceServer(
                url = url,
                username = s.username as? String,
                credential = s.credential as? String
            )
        }
        val config = KPeerConfig(
            initiator = initiator,
            iceServers = if (servers.isEmpty()) KPeerConfig.defaultIceServers() else servers,
            iceCandidateEmitPolicy = KIceCandidateEmitPolicy(
                flushInterval = flushInterval,
                maxBatchSize = maxBatchSize
            )
        )
        val peer = KPeer(
            context = KPeerContext(scope = MainScope(), platformContext = null),
            config = config
        )
        return JsKPeer(peer)
    }
}

private fun signalToJson(signal: KPeerSignal): Json = when (signal) {
    is KPeerOffer -> json("type" to "offer", "sdp" to signal.sdp)
    is KPeerAnswer -> json("type" to "answer", "sdp" to signal.sdp)
    KPeerEndOfCandidates -> json("type" to "end_of_candidates")
    is KPeerIceCandidate -> json(
        "type" to "ice",
        "candidate" to signal.candidate,
        "sdpMid" to signal.sdpMid,
        "sdpMLineIndex" to signal.sdpMLineIndex
    )
    else -> error("Unknown KPeerSignal implementation: ${signal::class}")
}

private fun jsonToSignal(obj: Json): KPeerSignal {
    val type = obj["type"] as? String ?: error("signal.type missing")
    return when (type) {
        "offer" -> KPeerOffer(sdp = obj["sdp"] as String)
        "answer" -> KPeerAnswer(sdp = obj["sdp"] as String)
        "end_of_candidates" -> KPeerEndOfCandidates
        "ice" -> KPeerIceCandidate(
            candidate = obj["candidate"] as String,
            sdpMid = obj["sdpMid"] as? String,
            sdpMLineIndex = (obj["sdpMLineIndex"] as? Number)?.toInt()
        )
        else -> error("Unknown signal.type=$type")
    }
}

private fun statsReportToJson(report: KPeerStatsReport): String {
    val statsJson = report.stats.joinToString(
        prefix = "[",
        postfix = "]",
        separator = ","
    ) { stat ->
        val valuesJson = stat.values.entries.joinToString(
            prefix = "{",
            postfix = "}",
            separator = ","
        ) { (k, v) ->
            jsonString(k) + ":" + statValueToJson(v)
        }
        "{" +
            "\"id\":" + jsonString(stat.id) + "," +
            "\"type\":" + jsonString(stat.type) + "," +
            "\"timestampUs\":" + stat.timestampUs + "," +
            "\"values\":" + valuesJson +
            "}"
    }
    return statsJson
}

private fun statValueToJson(v: KPeerStatValue): String = when (v) {
    is KPeerStatValue.Str -> jsonString(v.value)
    is KPeerStatValue.Num -> {
        val d = v.value
        if (d.isNaN() || d.isInfinite()) "null" else d.toString()
    }
    is KPeerStatValue.Bool -> v.value.toString()
    KPeerStatValue.Null -> "null"
}

private fun jsonString(s: String): String {
    val escaped = buildString(s.length + 16) {
        for (ch in s) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }
    return "\"" + escaped + "\""
}

