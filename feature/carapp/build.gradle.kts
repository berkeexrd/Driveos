plugins {
    alias(libs.plugins.driveos.android.library)
}

android {
    namespace = "com.driveos.feature.carapp"
}

dependencies {
    api(projects.core.model)
    api(libs.androidx.car.app)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.androidx.car.app.testing)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
