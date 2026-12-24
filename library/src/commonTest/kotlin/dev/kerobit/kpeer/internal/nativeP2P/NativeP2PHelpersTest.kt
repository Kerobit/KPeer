package dev.kerobit.kpeer.internal.nativeP2P

import dev.kerobit.kpeer.KChannelConfig
import dev.kerobit.kpeer.KPeerStatValue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class NativeP2PHelpersTest {

    @Test
    fun earlyFramesWaitForDiscoveryAndAreConsumedOnce() = runTest {
        val channel = NativeDataChannelCore(DataChannelState.OPEN, 0)
        channel.emitIncomingBytes(byteArrayOf(1))
        channel.emitIncomingBytes(byteArrayOf(2))
        channel.emitIncomingText("hello")
        assertEquals(listOf(1, 2), channel.incomingBytes.take(2).toList().map { it.single().toInt() })
        assertEquals("hello", channel.incomingText.first())
        channel.emitIncomingBytes(byteArrayOf(3))
        assertEquals(3, channel.incomingBytes.first().single().toInt())
    }

    @Test
    fun slowConsumersReceiveEveryFrameInOrder() = runTest {
        val channel = NativeDataChannelCore(DataChannelState.OPEN, 0)
        repeat(500) { channel.emitIncomingBytes(byteArrayOf(it.toByte())) }
        val received = channel.incomingBytes.take(500).toList().map { it.single() }
        assertEquals(List(500) { it.toByte() }, received)
    }

    @Test
    fun toStatValue_maps_basic_types() {
        assertEquals(KPeerStatValue.Null, toStatValue(null))
        assertEquals(KPeerStatValue.Str("abc"), toStatValue("abc"))
        assertEquals(KPeerStatValue.Bool(true), toStatValue(true))
        assertEquals(KPeerStatValue.Num(1.0), toStatValue(1))

        data class Foo(val a: Int)
        assertEquals(KPeerStatValue.Str(Foo(1).toString()), toStatValue(Foo(1)))
    }

    @Test
    fun channelConfig_toControlParams_sets_retransmits_only_when_unreliable() {
        val reliable = KChannelConfig(label = "ch1", ordered = true, reliable = true)
        val reliableParams = reliable.toControlParams()
        assertEquals(true, reliableParams.ordered)
        assertEquals(null, reliableParams.maxRetransmitsOrNull)

        val unreliable = KChannelConfig(label = "ch2", ordered = false, reliable = false)
        val unreliableParams = unreliable.toControlParams()
        assertEquals(false, unreliableParams.ordered)
        assertEquals(0, unreliableParams.maxRetransmitsOrNull)
    }

    @Test
    fun iceCandidateBuffer_queues_until_mark_then_flushes_in_order() {
        val received = mutableListOf<Int>()
        val buffer = IceCandidateBuffer<Int>()

        buffer.queueOrAdd(1) { received.add(it) }
        buffer.queueOrAdd(2) { received.add(it) }
        assertEquals(emptyList<Int>(), received)

        buffer.markRemoteDescriptionSetAndFlush { received.add(it) }
        assertEquals(listOf(1, 2), received)

        buffer.queueOrAdd(3) { received.add(it) }
        assertEquals(listOf(1, 2, 3), received)
    }

    @Test
    fun iceCandidateBuffer_keeps_candidates_that_arrive_before_the_description() {
        val received = mutableListOf<Int>()
        val buffer = IceCandidateBuffer<Int>()

        buffer.queueOrAdd(1) { received.add(it) }
        buffer.reset()
        buffer.queueOrAdd(2) { received.add(it) }
        buffer.markRemoteDescriptionSetAndFlush { received.add(it) }

        assertEquals(listOf(1, 2), received)
    }

    @Test
    fun iceCandidateBuffer_queues_again_while_a_later_description_is_applied() {
        val received = mutableListOf<Int>()
        val buffer = IceCandidateBuffer<Int>()
        buffer.markRemoteDescriptionSetAndFlush { received.add(it) }

        buffer.reset()
        buffer.queueOrAdd(1) { received.add(it) }
        assertEquals(emptyList<Int>(), received)
        buffer.markRemoteDescriptionSetAndFlush { received.add(it) }

        assertEquals(listOf(1), received)
    }

    @Test
    fun iceCandidateBuffer_discards_candidates_over_the_waiting_limit() {
        val received = mutableListOf<Int>()
        val buffer = IceCandidateBuffer<Int>()

        repeat(70) { candidate -> buffer.queueOrAdd(candidate) { received.add(it) } }
        buffer.markRemoteDescriptionSetAndFlush { received.add(it) }

        assertEquals((0 until 64).toList(), received)
    }
}
