package com.driveos.core.media.comms

import com.driveos.core.model.MessageNotification

/**
 * Pure conversion of captured notifications into distraction-safe [MessageNotification]s (A-027, COMPLIANCE §1.3/§2.1).
 *
 * - Included: `CATEGORY_MESSAGE` or MessagingStyle notifications; skipped: group summaries, ongoing notifications,
 *   DriveOS's own notifications, entries with neither sender nor text.
 * - Sender: last message's sender (group chats: "sender · conversation"), else conversation title, else title.
 * - Preview: last message text (else big text, else text), single line, whitespace collapsed, ≤ [MAX_PREVIEW_CHARS]
 *   with an ellipsis.
 * - Sensitive content (OTP/verification codes, `VISIBILITY_SECRET`): preview replaced by a neutral placeholder and
 *   digit runs masked in the sender, so codes never surface.
 * - Output newest first, capped at [MAX_MESSAGES]. Nothing is persisted.
 */
class MessageExtractor(
    private val ownPackage: String,
    private val sensitivePlaceholder: String,
) {

    fun extract(raw: RawNotification): MessageNotification? {
        if (raw.packageName == ownPackage || raw.isGroupSummary || raw.isOngoing) return null
        val isMessagingStyle = raw.template?.endsWith(MESSAGING_STYLE_SUFFIX) == true || raw.messages.isNotEmpty()
        if (raw.category != CATEGORY_MESSAGE && !isMessagingStyle) return null

        val last = raw.messages.lastOrNull { !it.text.isNullOrBlank() } ?: raw.messages.lastOrNull()
        val conversation = raw.conversationTitle.clean()
        val baseSender = last?.sender.clean() ?: conversation ?: raw.title.clean()
        val sender = if (raw.isGroupConversation && conversation != null && baseSender != null && baseSender != conversation) {
            "$baseSender · $conversation"
        } else {
            baseSender
        }
        val body = last?.text.clean() ?: raw.bigText.clean() ?: raw.text.clean()
        if (sender == null && body == null) return null

        val sensitive = raw.visibility == VISIBILITY_SECRET ||
            SensitiveContentDetector.isSensitive(body, raw.title, raw.text, raw.bigText, raw.conversationTitle)
        val safeSender = singleLine(sender ?: raw.appLabel).let { if (sensitive) SensitiveContentDetector.maskDigits(it) else it }
        val preview = if (sensitive) sensitivePlaceholder else truncate(singleLine(body.orEmpty()), MAX_PREVIEW_CHARS)

        return MessageNotification(
            key = raw.key,
            appPackage = raw.packageName,
            appLabel = raw.appLabel,
            sender = truncate(safeSender, MAX_SENDER_CHARS),
            preview = preview,
            postedAtEpochMs = last?.timestampEpochMs?.takeIf { it > 0 } ?: raw.postTimeEpochMs,
            canReply = raw.hasReplyAction,
        )
    }

    fun extractAll(raws: List<RawNotification>): List<MessageNotification> =
        raws.mapNotNull(::extract)
            .sortedByDescending { it.postedAtEpochMs }
            .take(MAX_MESSAGES)

    companion object {
        const val MAX_PREVIEW_CHARS = 120
        const val MAX_SENDER_CHARS = 60
        const val MAX_MESSAGES = 20
        const val CATEGORY_MESSAGE = "msg"
        const val VISIBILITY_SECRET = -1
        private const val MESSAGING_STYLE_SUFFIX = "MessagingStyle"
        private val WHITESPACE = Regex("\\s+")

        fun singleLine(text: String): String = text.replace(WHITESPACE, " ").trim()

        /** Truncates to at most [max] chars, using "…" as the last char when cut (avoids splitting surrogate pairs). */
        fun truncate(text: String, max: Int): String {
            if (text.length <= max) return text
            var end = max - 1
            if (end > 0 && Character.isHighSurrogate(text[end - 1])) end -= 1
            return text.substring(0, end).trimEnd() + "…"
        }

        private fun String?.clean(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
    }
}
