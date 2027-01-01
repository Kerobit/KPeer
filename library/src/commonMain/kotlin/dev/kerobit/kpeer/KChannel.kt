package dev.kerobit.kpeer

import dev.kerobit.kpeer.internal.KPeerConnection
import dev.kerobit.kpeer.internal.nativeP2P.DataChannelState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow

enum class KChannelState {
    CONNECTING,
    OPEN,
    CLOSING,
    CLOSED
}

/** Data channel wrapper exposed by KPeer. */
class KChannel internal constructor(
    private val context: KPeerContext,
    val label: String,
    private val connection: KPeerConnection
) {
    private val native = checkNotNull(connection.getDataChannel(label))
    private val _state = MutableStateFlow(native.currentState.toKChannelState())
    private val _bufferedAmount = MutableStateFlow(native.currentBufferedAmount)

    val state: Flow<KChannelState> = _state
    val currentState: KChannelState get() = _state.value
    /** Number of bytes currently queued for sending on the underlying transport. */
    val bufferedAmount: Flow<Long> = _bufferedAmount
    /** Latest known buffered amount value. */
    val currentBufferedAmount: Long
        get() = _bufferedAmount.value

    /** The first subscriber drains frames buffered during channel discovery. */
    val bytes: Flow<ByteArray> = native.incomingBytes.shareIn(context.scope, SharingStarted.Lazily, replay = 0)
    val text: Flow<String> = native.incomingText.shareIn(context.scope, SharingStarted.Lazily, replay = 0)

    init {
        context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            native.bufferedAmount.collect { _bufferedAmount.value = it }
        }
        context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            native.state.collect { _state.value = it.toKChannelState() }
        }
    }

    fun send(bytes: ByteArray): Boolean = connection.sendRaw(label, bytes)

    fun send(text: String): Boolean = connection.sendTextRaw(label, text)

    /** Registers a callback for binary messages received on this channel. */
    fun onBytes(handler: (ByteArray) -> Unit): KSubscription {
        val job = context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            bytes.collect(handler)
        }
        return KSubscription { job.cancel() }
    }

    /** Registers a callback for text messages received on this channel. */
    fun onText(handler: (String) -> Unit): KSubscription {
        val job = context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            text.collect(handler)
        }
        return KSubscription { job.cancel() }
    }

    /** Registers a callback for channel state changes. */
    fun onState(handler: (KChannelState) -> Unit): KSubscription {
        val job = context.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            state.collect(handler)
        }
        return KSubscription { job.cancel() }
    }

    fun close() {
        _state.value = KChannelState.CLOSING
        connection.closeDataChannel(label)
    }
}

private fun DataChannelState.toKChannelState(): KChannelState = when (this) {
    DataChannelState.OPEN -> KChannelState.OPEN
    DataChannelState.CLOSING -> KChannelState.CLOSING
    DataChannelState.CLOSED -> KChannelState.CLOSED
    DataChannelState.CONNECTING -> KChannelState.CONNECTING
}
