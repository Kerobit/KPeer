package dev.kerobit.kpeer.internal.nativeP2P

import android.content.Context
import dev.kerobit.kpeer.KChannelConfig
import dev.kerobit.kpeer.KPeerConnectionState
import dev.kerobit.kpeer.KPeerContext
import dev.kerobit.kpeer.KIceGatheringPolicy
import dev.kerobit.kpeer.KPeerEndOfCandidates
import dev.kerobit.kpeer.KPeerIceCandidate
import dev.kerobit.kpeer.KPeerIceSignal
import dev.kerobit.kpeer.KPeerSdpType
import dev.kerobit.kpeer.KPeerStat
import dev.kerobit.kpeer.KPeerStatsReport
import dev.kerobit.kpeer.internal.TransportConfig
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import org.webrtc.*
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

private object PeerConnectionHolder {
    var peerConnectionFactory: PeerConnectionFactory? = null

    fun getOrInit(context: Context): PeerConnectionFactory {
        if (peerConnectionFactory != null) return peerConnectionFactory!!
        val initOptions = PeerConnectionFactory.InitializationOptions.builder(context)
            .setEnableInternalTracer(false)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(initOptions)
        val options = PeerConnectionFactory.Options()
        peerConnectionFactory = PeerConnectionFactory.builder()
            .setOptions(options)
            .createPeerConnectionFactory()
        return peerConnectionFactory!!
    }
}

internal actual class NativePeerConnection actual constructor(
    private val config: TransportConfig,
    private val context: KPeerContext
) {
    private val localIceCandidatesChannel = Channel<KPeerIceSignal>(Channel.UNLIMITED)
    actual val localIceCandidates: Flow<KPeerIceSignal> = localIceCandidatesChannel.receiveAsFlow()

    private val _connectionState = MutableStateFlow(KPeerConnectionState.CONNECTING)
    actual val connectionState: Flow<KPeerConnectionState> = _connectionState.asStateFlow()

    actual val currentConnectionState: KPeerConnectionState
        get() = _connectionState.value

    private val _incomingDataChannels = MutableSharedFlow<NativeDataChannel>(extraBufferCapacity = 8)
    actual val incomingDataChannels: Flow<NativeDataChannel> = _incomingDataChannels.asSharedFlow()
    private val _negotiationNeeded = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    actual val negotiationNeeded: Flow<Unit> = _negotiationNeeded.asSharedFlow()

    private val iceCandidateBuffer = IceCandidateBuffer<IceCandidate>()

    private var peerConnection: PeerConnection? = null

    private val _peerConnection: PeerConnection
        get() = peerConnection ?: throw IllegalStateException("PeerConnection not started")

    actual fun startPeerConnection() {
        if (peerConnection != null) return

        val androidContext = context.platformContext as? Context
            ?: throw IllegalArgumentException("Android Context required for NativePeerConnection")
        val factory = PeerConnectionHolder.getOrInit(androidContext)
        val iceServers = config.iceServers.map { server ->
            val builder = PeerConnection.IceServer.builder(server.url)
            server.username?.let { builder.setUsername(it) }
            server.credential?.let { builder.setPassword(it) }
            builder.createIceServer()
        }
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = when (config.iceGatheringPolicy) {
                KIceGatheringPolicy.ONCE -> PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
                KIceGatheringPolicy.CONTINUAL -> PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
        }
        peerConnection = factory.createPeerConnection(rtcConfig, PeerConnectionObserver(this))
            ?: throw IllegalStateException("Failed to create PeerConnection")
    }

    actual suspend fun createOffer(): String = suspendCoroutine { cont ->
        val constraints = MediaConstraints()
        _peerConnection.createOffer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp?.let {
                    _peerConnection.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(sdp: SessionDescription?) {}
                        override fun onSetSuccess() {
                            cont.resume(it.description)
                        }
                        override fun onCreateFailure(error: String?) {}
                        override fun onSetFailure(error: String?) {
                            cont.resumeWithException(Exception("Failed to set local description: $error"))
                        }
                    }, it)
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                cont.resumeWithException(Exception("Failed to create offer: $error"))
            }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    actual suspend fun createAnswer(): String = suspendCoroutine { cont ->
        val constraints = MediaConstraints()
        _peerConnection.createAnswer(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                sdp?.let {
                    _peerConnection.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(sdp: SessionDescription?) {}
                        override fun onSetSuccess() {
                            cont.resume(it.description)
                        }
                        override fun onCreateFailure(error: String?) {}
                        override fun onSetFailure(error: String?) {
                            cont.resumeWithException(Exception("Failed to set local description: $error"))
                        }
                    }, it)
                }
            }
            override fun onSetSuccess() {}
            override fun onCreateFailure(error: String?) {
                cont.resumeWithException(Exception("Failed to create answer: $error"))
            }
            override fun onSetFailure(error: String?) {}
        }, constraints)
    }

    actual suspend fun setRemoteDescription(type: KPeerSdpType, sdp: String): Unit = suspendCoroutine { cont ->
        // Prepare for a new remote description application.
        // During this window, ICE candidates received via `addIceCandidate(...)` must be buffered.
        iceCandidateBuffer.reset()
        val rtcType = when (type) {
            KPeerSdpType.OFFER -> SessionDescription.Type.OFFER
            KPeerSdpType.ANSWER -> SessionDescription.Type.ANSWER
        }
        val sessionDescription = SessionDescription(rtcType, sdp)
        _peerConnection.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription?) {}
            override fun onSetSuccess() {
                iceCandidateBuffer.markRemoteDescriptionSetAndFlush { candidate ->
                    _peerConnection.addIceCandidate(candidate)
                }
                cont.resume(Unit)
            }
            override fun onCreateFailure(error: String?) {}
            override fun onSetFailure(error: String?) {
                cont.resumeWithException(Exception("Failed to set remote description: $error"))
            }
        }, sessionDescription)
    }

    actual fun addIceCandidate(candidate: KPeerIceCandidate) {
        val iceCandidate = IceCandidate(
            candidate.sdpMid,
            candidate.sdpMLineIndex ?: 0,
            candidate.candidate
        )
        iceCandidateBuffer.queueOrAdd(iceCandidate) { nativeCandidate ->
            _peerConnection.addIceCandidate(nativeCandidate)
        }
    }

    actual fun endOfCandidates() = Unit

    actual suspend fun getStats(): KPeerStatsReport = suspendCoroutine { cont ->
        try {
            _peerConnection.getStats(object : RTCStatsCollectorCallback {
                override fun onStatsDelivered(report: RTCStatsReport) {
                    cont.resume(report.toTyped())
                }
            })
        } catch (e: Exception) {
            cont.resumeWithException(e)
        }
    }

    actual fun close() {
        peerConnection?.close()
        peerConnection = null
        localIceCandidatesChannel.close()
        _connectionState.value = KPeerConnectionState.DISCONNECTED
    }

    internal fun onIceCandidate(candidate: IceCandidate) {
        val signalCandidate = KPeerIceCandidate(
            sdpMid = candidate.sdpMid,
            sdpMLineIndex = candidate.sdpMLineIndex,
            candidate = candidate.sdp
        )
        localIceCandidatesChannel.trySend(signalCandidate)
    }

    internal fun onIceGatheringComplete() {
        localIceCandidatesChannel.trySend(KPeerEndOfCandidates)
    }

    internal fun onConnectionStateChange(state: PeerConnection.IceConnectionState) {
        val kpeerState = when (state) {
            PeerConnection.IceConnectionState.NEW,
            PeerConnection.IceConnectionState.CHECKING -> KPeerConnectionState.CONNECTING
            PeerConnection.IceConnectionState.CONNECTED,
            PeerConnection.IceConnectionState.COMPLETED -> KPeerConnectionState.CONNECTED
            PeerConnection.IceConnectionState.DISCONNECTED -> KPeerConnectionState.DISCONNECTED
            PeerConnection.IceConnectionState.FAILED -> KPeerConnectionState.FAILED
            PeerConnection.IceConnectionState.CLOSED -> KPeerConnectionState.DISCONNECTED
        }
        _connectionState.value = kpeerState
    }

    internal fun onDataChannel(channel: DataChannel) {
        val native = NativeDataChannel(channel)
        _incomingDataChannels.tryEmit(native)
    }

    internal fun onNegotiationNeeded() {
        _negotiationNeeded.tryEmit(Unit)
    }

    actual fun createDataChannel(config: KChannelConfig): NativeDataChannel? {
        val controlParams = config.toControlParams()
        val controlConfig = DataChannel.Init().apply {
            ordered = controlParams.ordered
            controlParams.maxRetransmitsOrNull?.let { maxRetransmits = it }
        }
        return _peerConnection.createDataChannel(config.label, controlConfig)?.let { dc ->
            config.bufferedAmountLowThreshold?.let { threshold ->
                // Not all Android WebRTC builds expose this API. Try via reflection when present.
                runCatching {
                    dc.javaClass
                        .getMethod("setBufferedAmountLowThreshold", Long::class.javaPrimitiveType)
                        .invoke(dc, threshold)
                }
            }
            NativeDataChannel(dc)
        }
    }
}

private class PeerConnectionObserver(
    private val owner: NativePeerConnection
) : PeerConnection.Observer {
    override fun onIceCandidate(candidate: IceCandidate?) {
        candidate?.let { owner.onIceCandidate(it) }
    }
    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
    override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
        state?.let { owner.onConnectionStateChange(it) }
    }
    override fun onIceConnectionReceivingChange(receiving: Boolean) {}
    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
        if (state == PeerConnection.IceGatheringState.COMPLETE) owner.onIceGatheringComplete()
    }
    override fun onAddStream(stream: MediaStream?) {}
    override fun onRemoveStream(stream: MediaStream?) {}
    override fun onDataChannel(channel: DataChannel?) {
        channel?.let { owner.onDataChannel(it) }
    }
    override fun onRenegotiationNeeded() {
        owner.onNegotiationNeeded()
    }
    override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
}

private fun RTCStatsReport.toTyped(): KPeerStatsReport {
    val stats = statsMap.values.map { stat ->
        val values = stat.members.mapValues { (_, v) -> toStatValue(v) }
        KPeerStat(
            id = stat.id,
            type = stat.type,
            timestampUs = stat.timestampUs.toLong(),
            values = values
        )
    }
    return KPeerStatsReport(stats = stats)
}
