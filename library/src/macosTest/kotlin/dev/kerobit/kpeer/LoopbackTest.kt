package dev.kerobit.kpeer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Two peers over the native WebRTC library, without ICE servers or a signaling service. */
class LoopbackTest {
    private class Side(scope: CoroutineScope, initiator: Boolean) {
        val peer = KPeer(
            KPeerContext(scope),
            KPeerConfig(initiator, iceServers = emptyList(), autoNegotiation = false),
        )
        val channels = Channel<KChannel>(Channel.UNLIMITED)
        val completed = CompletableDeferred<Unit>()
    }

    private fun CoroutineScope.wire(from: Side, to: Side) {
        val ordered = Channel<KPeerSignal>(Channel.UNLIMITED)
        launch(start = CoroutineStart.UNDISPATCHED) {
            from.peer.signals.collect {
                if (it == KPeerEndOfCandidates) from.completed.complete(Unit)
                ordered.trySend(it)
            }
        }
        launch(start = CoroutineStart.UNDISPATCHED) {
            from.peer.channels.collect { from.channels.trySend(it) }
        }
        launch { for (signal in ordered) to.peer.signal(signal) }
    }

    @Test
    fun exchangesFramesDrainsTheBufferAndCompletesGathering() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val caller = Side(scope, initiator = true)
        val answerer = Side(scope, initiator = false)
        try {
            withTimeout(20_000) {
                scope.wire(caller, answerer)
                scope.wire(answerer, caller)
                caller.peer.createChannel(KChannelConfig("reliable", ordered = true, reliable = true))
                caller.peer.createChannel(KChannelConfig("realtime", ordered = false, reliable = false))
                caller.peer.offer()

                val outgoing = List(2) { caller.channels.receive() }.first { it.label == "reliable" }
                val incoming = List(2) { answerer.channels.receive() }.first { it.label == "reliable" }
                outgoing.state.first { it == KChannelState.OPEN }

                val frames = List(400) { index -> ByteArray(4_000) { (index + it).toByte() } }
                val received = Channel<ByteArray>(Channel.UNLIMITED)
                scope.launch {
                    incoming.bytes.collect {
                        delay(1)
                        received.send(it)
                    }
                }
                for (frame in frames) {
                    while (outgoing.currentBufferedAmount >= 65_536) delay(1)
                    assertEquals(true, outgoing.send(frame))
                }
                for (frame in frames) assertContentEquals(frame, received.receive())
                while (outgoing.currentBufferedAmount != 0L) delay(5)

                caller.completed.await()
                answerer.completed.await()
            }
        } finally {
            caller.peer.close()
            answerer.peer.close()
            scope.cancel()
        }
    }
}
