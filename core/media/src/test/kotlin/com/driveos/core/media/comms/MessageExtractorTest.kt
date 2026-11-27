package com.driveos.core.media.comms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MessageExtractorTest {
    private val extractor = MessageExtractor(
        ownPackage = "com.driveos.app",
        sensitivePlaceholder = "Sensitive content hidden",
    )

    private fun raw(
        key: String = "k1",
        pkg: String = "com.whatsapp",
        category: String? = MessageExtractor.CATEGORY_MESSAGE,
        title: String? = "Alex",
        text: String? = "On my way!",
        isGroupSummary: Boolean = false,
        isOngoing: Boolean = false,
        visibility: Int = 0,
        messages: List<RawMessage> = emptyList(),
        conversationTitle: String? = null,
        isGroupConversation: Boolean = false,
        postTime: Long = 1_000L,
        hasReply: Boolean = true,
    ) = RawNotification(
        key = key,
        packageName = pkg,
        appLabel = "WhatsApp",
        category = category,
        isGroupSummary = isGroupSummary,
        isOngoing = isOngoing,
        title = title,
        text = text,
        bigText = null,
        conversationTitle = conversationTitle,
        isGroupConversation = isGroupConversation,
        messages = messages,
        template = null,
        visibility = visibility,
        postTimeEpochMs = postTime,
        hasReplyAction = hasReply,
        callType = null,
        usesChronometer = false,
        hasFullScreenIntent = false,
        whenEpochMs = postTime,
    )

    @Test
    fun `filters own package summaries ongoing and non-message notifications`() {
        assertThat(extractor.extract(raw(pkg = "com.driveos.app"))).isNull()
        assertThat(extractor.extract(raw(isGroupSummary = true))).isNull()
        assertThat(extractor.extract(raw(isOngoing = true))).isNull()
        assertThat(extractor.extract(raw(category = "promo"))).isNull()
    }

    @Test
    fun `extracts group conversation sender truncates long body and masks OTP`() {
        val group = extractor.extract(
            raw(
                conversationTitle = "Road Trip",
                isGroupConversation = true,
                messages = listOf(RawMessage("Ece", "Line1\nLine2   " + "a".repeat(150), 2_000L)),
            ),
        )
        assertThat(group).isNotNull()
        assertThat(group!!.sender).isEqualTo("Ece · Road Trip")
        assertThat(group.preview.length).isAtMost(MessageExtractor.MAX_PREVIEW_CHARS)
        assertThat(group.preview).endsWith("…")
        assertThat(group.preview).doesNotContain("\n")

        val otp = extractor.extract(
            raw(title = "Bank 4829", text = "Doğrulama kodunuz 839201"),
        )
        assertThat(otp).isNotNull()
        assertThat(otp!!.preview).isEqualTo("Sensitive content hidden")
        assertThat(otp.sender).doesNotContain("4829")
    }
}
