package com.driveos.core.media.comms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SensitiveContentDetectorTest {
    @Test
    fun `detects English and Turkish verification codes and ignores normal numbers`() {
        assertThat(SensitiveContentDetector.isSensitive("Your verification code is 482910")).isTrue()
        assertThat(SensitiveContentDetector.isSensitive("OTP: 123 456")).isTrue()
        assertThat(SensitiveContentDetector.isSensitive("Tek kullanımlık şifreniz: 7492")).isTrue()
        assertThat(SensitiveContentDetector.isSensitive("Doğrulama kodunuz 5511-2233")).isTrue()

        // Normal messages with numbers without auth keywords
        assertThat(SensitiveContentDetector.isSensitive("Meet me at gate 4820 at 5pm")).isFalse()
        assertThat(SensitiveContentDetector.isSensitive("No digits here, just password talk")).isFalse()
        assertThat(SensitiveContentDetector.maskDigits("Bank 482910")).isEqualTo("Bank ••••")
    }
}
