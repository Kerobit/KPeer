package dev.kerobit.kpeer

/** How long a peer keeps looking for local ICE candidates. Browsers always gather once. */
enum class KIceGatheringPolicy {
    /**
     * Gathers a single time and then emits [KPeerEndOfCandidates].
     * A network that appears later is not used by this peer.
     */
    ONCE,

    /**
     * Keeps gathering while the peer lives, so it can move to a new network.
     * Android and Apple never emit [KPeerEndOfCandidates] in this mode.
     */
    CONTINUAL
}
