package dev.kerobit.kpeer.internal

import dev.kerobit.kpeer.IceServer
import dev.kerobit.kpeer.KIceGatheringPolicy

internal data class TransportConfig(
    val iceServers: List<IceServer>,
    val iceGatheringPolicy: KIceGatheringPolicy
)
