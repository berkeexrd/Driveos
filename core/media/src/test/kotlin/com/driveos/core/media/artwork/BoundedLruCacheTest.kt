package com.driveos.core.media.artwork

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class BoundedLruCacheTest {
    @Test
    fun `evicts least recently used by entry count and byte limit`() {
        val cache = BoundedLruCache<String, ByteArray>(maxBytes = 100L, maxEntries = 3) { it.size.toLong() }
        cache.put("a", ByteArray(30))
        cache.put("b", ByteArray(30))
        cache.put("c", ByteArray(30))
        // Touch "a" so "b" becomes eldest
        assertThat(cache.get("a")).isNotNull()
        // Insert "d" -> exceeds maxEntries (3) and maxBytes (100), evicts "b"
        cache.put("d", ByteArray(30))
        assertThat(cache.keys()).containsExactly("c", "a", "d").inOrder()
        assertThat(cache.bytes).isEqualTo(90L)

        // Oversized item is not cached
        cache.put("huge", ByteArray(150))
        assertThat(cache.get("huge")).isNull()
        assertThat(cache.size).isEqualTo(3)
    }
}
