plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.core.media"
}

dependencies {
    api(projects.core.model)
    // Framework MediaSessionManager/MediaController are used directly (other apps' sessions); NotificationCompat
    // (MessagingStyle extraction, enabled-listener lookup) and ContextCompat come from core-ktx.
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric) {
        exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
    }
    testImplementation(libs.androidx.test.core)
}
