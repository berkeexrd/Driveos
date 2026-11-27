plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.core.projection"
}

dependencies {
    api(projects.core.model)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
