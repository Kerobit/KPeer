package dev.kerobit.kpeer

import dev.kerobit.kpeer.internal.KPeerConnection
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class KSignaler(
    private val context: KPeerContext,
    private val config: KPeerConfig,
    private val connection: KPeerConnection,
    private val logger: KPeerLogger,
    private val signalsSink: MutableSharedFlow<KPeerSignal>
) {
    private var signalingJob: Job? = null
    private var offerJob: Job? = null
    private var started = false
    private var pendingOffer = false
    private val signalMutex = Mutex()
    private val remoteIce = RemoteIce()

    init {
        context.scope.launch {
            connection.negotiationNeeded.collect {
                if (config.initiator) {
                    requestOffer()
                }
            }
        }
        if (config.initiator) {
            startAsInitiator()
        }
    }

    fun ensureStarted() {
        if (started) return
        started = true
        connection.startConnect()
        if (signalingJob == null) {
            signalingJob = context.scope.launch {
                connection.localIceCandidates.forwardIce(config.iceCandidateEmitPolicy) { signal ->
                    if (connection.currentConnectionState != KPeerConnectionState.FAILED) {
                        signalsSink.emit(signal)
                    }
                }
            }
        }
    }

    suspend fun handleSignal(remote: KPeerSignal) {
        signalMutex.withLock {
            when (remote) {
                is KPeerOffer -> {
                    // The answering side lazily starts the transport when the first offer arrives.
                    if (!config.initiator) {
                        ensureStarted()
                    }
                    connection.setRemoteDescription(KPeerSdpType.OFFER, remote.sdp)

                    if (!config.initiator) {
                        val answerSdp = connection.createAnswer()
                        signalsSink.emit(KPeerAnswer(sdp = answerSdp))
                    }
                }
                is KPeerAnswer -> {
                    connection.setRemoteDescription(KPeerSdpType.ANSWER, remote.sdp)
                }
                is KPeerIceSignal -> {
                    if (!remoteIce.accept(remote)) return
                    ensureStarted()
                    when (remote) {
                        KPeerEndOfCandidates -> connection.endOfCandidates()
                        is KPeerIceCandidate -> connection.addIceCandidate(remote)
                    }
                }
                else -> Unit
            }
        }
    }

    fun close() {
        signalingJob?.cancel()
        offerJob?.cancel()
    }

    private fun startAsInitiator() {
        ensureStarted()
    }

    private fun requestOffer() {
        if (!config.initiator) return
        ensureStarted()
        if (offerJob?.isActive == true) {
            // Multiple channel creations can trigger renegotiation back-to-back. Collapse them
            // into a single extra offer once the current createOffer() finishes.
            pendingOffer = true
            return
        }
        offerJob = context.scope.launch {
            do {
                pendingOffer = false
                try {
                    val offerSdp = connection.createOffer()
                    signalsSink.emit(KPeerOffer(sdp = offerSdp))
                } catch (e: Exception) {
                    logger.warn("Failed to create offer: ${e.message}")
                }
            } while (pendingOffer)
        }
    }
}
