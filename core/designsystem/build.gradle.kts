plugins {
    alias(libs.plugins.driveos.android.library.compose)
    alias(libs.plugins.driveos.android.test.roborazzi)
}

android {
    namespace = "com.driveos.core.designsystem"
}

dependencies {
    api(projects.core.model)
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.ui.util)
    implementation(libs.androidx.core.ktx)
}
