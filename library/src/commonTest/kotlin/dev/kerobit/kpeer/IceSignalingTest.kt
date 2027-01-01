package dev.kerobit.kpeer

import dev.kerobit.kpeer.internal.nativeP2P.IceCandidateBuffer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IceSignalingTest {
    private val first = KPeerIceCandidate("first", "0", 0)
    private val second = first.copy(candidate = "second")

    @Test
    fun completionFlushesInOrderAndANewGatheringPassFollows() = runTest {
        for (policy in listOf(KIceCandidateEmitPolicy(0), KIceCandidateEmitPolicy(50), KIceCandidateEmitPolicy(50, 2))) {
            val sent = mutableListOf<KPeerIceSignal>()
            flowOf(first, second, KPeerEndOfCandidates, first, KPeerEndOfCandidates).forwardIce(policy) {
                delay(1)
                sent.add(it)
            }
            assertEquals(listOf(first, second, KPeerEndOfCandidates, first, KPeerEndOfCandidates), sent)
        }
    }

    @Test
    fun completionWithoutCandidatesIsForwarded() = runTest {
        val sent = mutableListOf<KPeerIceSignal>()
        flowOf(KPeerEndOfCandidates).forwardIce(KIceCandidateEmitPolicy()) { sent.add(it) }
        assertEquals(listOf<KPeerIceSignal>(KPeerEndOfCandidates), sent)
    }

    @Test
    fun candidatesWithoutTextOrLineAreNotUsable() {
        assertFalse(first.copy(sdpMLineIndex = null).isUsable)
        assertFalse(first.copy(candidate = "").isUsable)
        assertTrue(first.isUsable)
    }

    @Test
    fun browserCompletionBeforeSdpIsAppliedAfterQueuedCandidates() {
        val buffer = IceCandidateBuffer<String>()
        val applied = mutableListOf<String?>()
        repeat(65) { index -> buffer.queueOrAdd(index.toString()) { applied.add(it) } }
        buffer.endOfCandidates { applied.add(null) }
        buffer.reset()
        assertTrue(applied.isEmpty())
        buffer.markRemoteDescriptionSetAndFlush { applied.add(it) }
        assertEquals((0 until 64).map { it.toString() } + listOf(null), applied)
    }
}
