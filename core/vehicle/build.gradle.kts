plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.core.vehicle"
}

dependencies {
    api(projects.core.model)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
