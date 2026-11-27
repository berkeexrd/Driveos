package com.driveos.core.media.comms

import com.driveos.core.model.FavoriteContact

/** Pure favourites logic: number normalisation, profile+starred merge, upsert/remove. */
object FavoriteContacts {

    /** Ids of contacts imported from the system "starred" list (read-only; not stored in the profile). */
    const val STARRED_ID_PREFIX = "starred:"

    /**
     * Comparison key for phone numbers: digits only, last 10 digits (so "+90 532 123 45 67" == "0532 123 45 67").
     * Numbers without digits (e.g. SIP addresses) compare by their trimmed lower-case text.
     */
    fun normalizedKey(number: String): String {
        val digits = number.filter { it.isDigit() }
        if (digits.isEmpty()) return number.trim().lowercase()
        return if (digits.length > 10) digits.takeLast(10) else digits
    }

    /** Profile favourites first (their order kept), then starred contacts whose number is not already present. */
    fun merge(profileFavorites: List<FavoriteContact>, starred: List<FavoriteContact>): List<FavoriteContact> {
        val seen = HashSet<String>()
        val out = ArrayList<FavoriteContact>(profileFavorites.size + starred.size)
        for (c in profileFavorites + starred) {
            if (c.phoneNumber.isBlank()) continue
            if (seen.add(normalizedKey(c.phoneNumber))) out += c
        }
        return out
    }

    /** Replaces the favourite with the same id or the same normalised number; otherwise appends. */
    fun upsert(favorites: List<FavoriteContact>, contact: FavoriteContact): List<FavoriteContact> {
        val key = normalizedKey(contact.phoneNumber)
        val index = favorites.indexOfFirst { it.id == contact.id }
            .takeIf { it >= 0 }
            ?: favorites.indexOfFirst { normalizedKey(it.phoneNumber) == key }
        return if (index >= 0) {
            favorites.toMutableList().also { it[index] = contact }
                .filterIndexed { i, c -> i == index || normalizedKey(c.phoneNumber) != key }
        } else {
            favorites + contact
        }
    }

    fun remove(favorites: List<FavoriteContact>, contactId: String): List<FavoriteContact> =
        favorites.filterNot { it.id == contactId }
}
