package dev.kerobit.kpeer

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Called under the same lock as remote SDP processing. */
internal class RemoteIce {
    private var complete = false

    fun accept(signal: KPeerIceSignal): Boolean {
        if (complete) return false
        when (signal) {
            KPeerEndOfCandidates -> complete = true
            is KPeerIceCandidate -> if (signal.candidate.isEmpty() || signal.sdpMLineIndex == null) return false
        }
        return true
    }
}

/** Serialize timer and size flushes with completion, even when the signal consumer suspends. */
internal suspend fun Flow<KPeerIceSignal>.forwardIce(
    policy: KIceCandidateEmitPolicy,
    send: suspend (KPeerIceSignal) -> Unit
) = coroutineScope {
    val pending = mutableListOf<KPeerIceCandidate>()
    val mutex = Mutex()
    var timer: Job? = null

    suspend fun flush() {
        timer = null
        pending.forEach { send(it) }
        pending.clear()
    }

    takeWhile { signal ->
        mutex.withLock {
            when (signal) {
                KPeerEndOfCandidates -> {
                    timer?.cancel()
                    flush()
                    send(signal)
                    false
                }
                is KPeerIceCandidate -> {
                    if (signal.candidate.isEmpty()) return@withLock true
                    pending.add(signal)
                    if (policy.flushInterval == 0L || pending.size == policy.maxBatchSize) {
                        timer?.cancel()
                        flush()
                    } else if (timer == null) {
                        timer = launch {
                            delay(policy.flushInterval)
                            mutex.withLock { flush() }
                        }
                    }
                    true
                }
            }
        }
    }.collect {}
}
