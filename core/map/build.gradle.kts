plugins {
    alias(libs.plugins.driveos.android.library.compose)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.core.map"
}

dependencies {
    api(projects.core.model)
    implementation(projects.core.designsystem)
    implementation(libs.maplibre.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
