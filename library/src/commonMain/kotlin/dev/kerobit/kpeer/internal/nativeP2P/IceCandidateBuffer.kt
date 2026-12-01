package dev.kerobit.kpeer.internal.nativeP2P

/**
 * Buffers ICE candidates received before the remote description is applied.
 *
 * An offer or answer can arrive after some of its candidates, so candidates already waiting
 * are kept when a remote description starts to be applied. At most [MAX_PENDING_CANDIDATES]
 * wait; later ones are discarded.
 *
 * Usage pattern:
 * - Call [reset] before starting a new `setRemoteDescription(...)`.
 * - Use [queueOrAdd] in `addIceCandidate(...)`.
 * - After `setRemoteDescription(...)` succeeds, call [markRemoteDescriptionSetAndFlush].
 */
internal class IceCandidateBuffer<T> {
    private val queue = mutableListOf<T>()
    private var remoteDescriptionSet: Boolean = false

    /** Makes new candidates wait again. Those already waiting are not discarded. */
    fun reset() {
        remoteDescriptionSet = false
    }

    fun clearQueue() {
        queue.clear()
    }

    fun queueOrAdd(candidate: T, add: (T) -> Unit) {
        if (remoteDescriptionSet) {
            add(candidate)
        } else if (queue.size < MAX_PENDING_CANDIDATES) {
            queue.add(candidate)
        }
    }

    fun markRemoteDescriptionSetAndFlush(add: (T) -> Unit) {
        if (remoteDescriptionSet) return
        remoteDescriptionSet = true
        if (queue.isEmpty()) return
        val toFlush = queue.toList()
        queue.clear()
        toFlush.forEach(add)
    }

    companion object {
        const val MAX_PENDING_CANDIDATES = 64
    }
}
