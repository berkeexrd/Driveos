plugins {
    alias(libs.plugins.driveos.android.feature)
    alias(libs.plugins.driveos.android.test.roborazzi)
}

android {
    namespace = "com.driveos.feature.dashboard"
}

dependencies {
    implementation(projects.core.adaptive)
    implementation(projects.core.camera)
    implementation(projects.core.map)
    implementation(projects.core.projection)
    implementation(libs.androidx.compose.material3.windowSizeClass)
    implementation(libs.androidx.window)
}
