package social.hop.call

/**
 * Mixes the audio of the legs of a group call into one stream.
 *
 * Every leg delivers one 20 ms frame, 50 times a second, on its own clock. A mixed frame is
 * produced as soon as every leg has one waiting, so with one leg audio passes straight through
 * and with several they stay in step. A leg that has stopped delivering (it ended, or its link
 * stalled) must not hold the others up: once any leg has [MAX_DEPTH] frames waiting, a frame is
 * produced from whatever is there.
 */
internal class LegMixer(private val out: (ShortArray) -> Unit) {
    private val queues = LinkedHashMap<String, ArrayDeque<ShortArray>>()

    @Synchronized
    fun push(leg: String, pcm: ShortArray) {
        queues.getOrPut(leg) { ArrayDeque() }.addLast(pcm)
        while (queues.isNotEmpty()) {
            val allReady = queues.values.all { it.isNotEmpty() }
            val backedUp = queues.values.any { it.size >= MAX_DEPTH }
            if (!allReady && !backedUp) break
            out(mixOne())
        }
    }

    /** A leg left the call: stop waiting for it. */
    @Synchronized
    fun remove(leg: String) {
        queues.remove(leg)
        // Frames that were only waiting on this leg can go out now.
        while (queues.isNotEmpty() && queues.values.all { it.isNotEmpty() }) out(mixOne())
    }

    @Synchronized
    fun clear() = queues.clear()

    @Synchronized
    fun legs(): Set<String> = queues.keys.toSet()

    private fun mixOne(): ShortArray {
        val frames = queues.values.mapNotNull { it.removeFirstOrNull() }
        if (frames.size == 1) return frames[0]
        val size = frames.maxOf { it.size }
        val mixed = ShortArray(size)
        for (i in 0 until size) {
            var sum = 0
            for (f in frames) if (i < f.size) sum += f[i]
            mixed[i] = sum.coerceIn(-32768, 32767).toShort()
        }
        return mixed
    }

    private companion object {
        /** 60 ms of one leg waiting on another. */
        const val MAX_DEPTH = 3
    }
}
