plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.core.media"
}

dependencies {
    api(projects.core.model)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
