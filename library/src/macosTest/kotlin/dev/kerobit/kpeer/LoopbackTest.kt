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
    private class Side(scope: CoroutineScope, initiator: Boolean, gathering: KIceGatheringPolicy) {
        val peer = KPeer(
            KPeerContext(scope),
            KPeerConfig(
                initiator,
                iceServers = emptyList(),
                autoNegotiation = false,
                iceGatheringPolicy = gathering,
            ),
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
        val caller = Side(scope, initiator = true, KIceGatheringPolicy.ONCE)
        val answerer = Side(scope, initiator = false, KIceGatheringPolicy.ONCE)
        try {
            withTimeout(20_000) {
                scope.wire(caller, answerer)
                scope.wire(answerer, caller)
                caller.peer.createChannel(KChannelConfig("files", ordered = true, reliable = true))
                caller.peer.createChannel(KChannelConfig("telemetry", ordered = false, reliable = false))
                caller.peer.offer()

                val outgoing = List(2) { caller.channels.receive() }.first { it.label == "files" }
                val incoming = List(2) { answerer.channels.receive() }.first { it.label == "files" }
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

    @Test
    fun offersAgainForALaterChannelWhileGatheringContinues() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val caller = Side(scope, initiator = true, KIceGatheringPolicy.CONTINUAL)
        val answerer = Side(scope, initiator = false, KIceGatheringPolicy.CONTINUAL)
        val answers = Channel<Unit>(Channel.UNLIMITED)
        try {
            withTimeout(20_000) {
                scope.wire(caller, answerer)
                scope.wire(answerer, caller)
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    answerer.peer.signals.collect { if (it is KPeerAnswer) answers.send(Unit) }
                }
                for (label in listOf("first", "second")) {
                    val outgoing = checkNotNull(caller.peer.createChannel(KChannelConfig(label)))
                    caller.peer.offer()
                    answers.receive()
                    outgoing.state.first { it == KChannelState.OPEN }
                    assertEquals(label, answerer.channels.receive().label)
                }
                assertEquals(false, caller.completed.isCompleted)
                assertEquals(false, answerer.completed.isCompleted)
            }
        } finally {
            caller.peer.close()
            answerer.peer.close()
            scope.cancel()
        }
    }
}
