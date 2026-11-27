package com.driveos.core.media.artwork

/**
 * Small thread-safe LRU bounded by both total size ([maxBytes], measured by [sizeOf]) and [maxEntries].
 * A single value larger than [maxBytes] is not cached.
 */
class BoundedLruCache<K : Any, V : Any>(
    private val maxBytes: Long,
    private val maxEntries: Int,
    private val sizeOf: (V) -> Long,
) {
    private val map = LinkedHashMap<K, V>(maxEntries + 1, 0.75f, true)
    private var totalBytes = 0L

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V) {
        val size = sizeOf(value)
        map.remove(key)?.let { totalBytes -= sizeOf(it) }
        if (size > maxBytes) return
        map[key] = value
        totalBytes += size
        trim()
    }

    @Synchronized
    fun clear() {
        map.clear()
        totalBytes = 0L
    }

    @get:Synchronized
    val size: Int get() = map.size

    @get:Synchronized
    val bytes: Long get() = totalBytes

    @Synchronized
    fun keys(): List<K> = map.keys.toList()

    private fun trim() {
        val it = map.entries.iterator()
        while ((totalBytes > maxBytes || map.size > maxEntries) && it.hasNext()) {
            val eldest = it.next()
            totalBytes -= sizeOf(eldest.value)
            it.remove()
        }
    }
}
