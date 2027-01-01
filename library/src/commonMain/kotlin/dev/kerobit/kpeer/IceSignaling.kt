package dev.kerobit.kpeer

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val KPeerIceCandidate.isUsable: Boolean
    get() = candidate.isNotEmpty() && sdpMLineIndex != null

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

    collect { signal ->
        mutex.withLock {
            when (signal) {
                KPeerEndOfCandidates -> {
                    timer?.cancel()
                    flush()
                    send(signal)
                }
                is KPeerIceCandidate -> {
                    if (signal.candidate.isEmpty()) return@withLock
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
                }
            }
        }
    }
}
