package social.hop.util

/**
 * A least-recently-used cache with the same shape as `android.util.LruCache` (the subset Hop
 * uses), so shared code caches the same way on every platform. Thread-safe.
 */
open class LruCache<K : Any, V : Any>(private val maxSize: Int) {
    private val map = LinkedHashMap<K, V>(16, 0.75f, true)
    private var size = 0

    /** The size of one entry, in the units of `maxSize` (1 by default: counts entries). */
    protected open fun sizeOf(key: K, value: V): Int = 1

    @Synchronized fun get(key: K): V? = map[key]

    @Synchronized fun put(key: K, value: V): V? {
        val previous = map.put(key, value)
        size += sizeOf(key, value)
        if (previous != null) size -= sizeOf(key, previous)
        trimToSize(maxSize)
        return previous
    }

    @Synchronized fun remove(key: K): V? = map.remove(key)?.also { size -= sizeOf(key, it) }

    @Synchronized fun evictAll() {
        map.clear()
        size = 0
    }

    @Synchronized fun size(): Int = size

    @Synchronized fun trimToSize(max: Int) {
        val it = map.entries.iterator()
        while (size > max && it.hasNext()) {
            val e = it.next()
            it.remove()
            size -= sizeOf(e.key, e.value)
        }
    }
}
