plugins {
    alias(libs.plugins.driveos.android.library.compose)
    alias(libs.plugins.driveos.android.test.roborazzi)
}

android {
    namespace = "com.driveos.core.adaptive"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.designsystem)
    api(libs.androidx.compose.material3.windowSizeClass)
    api(libs.androidx.window)
    implementation(libs.androidx.compose.material3)
}
