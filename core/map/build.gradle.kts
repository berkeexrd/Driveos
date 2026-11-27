plugins {
    alias(libs.plugins.driveos.android.library.compose)
    alias(libs.plugins.driveos.hilt)
    alias(libs.plugins.driveos.android.test.roborazzi)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.driveos.core.map"
    testOptions {
        unitTests.all {
            // Robolectric + native graphics rendering of real vector tiles needs some headroom.
            it.maxHeapSize = "1536m"
        }
    }
}

dependencies {
    api(projects.core.model)
    implementation(libs.maplibre.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}

configurations.matching { it.name.contains("UnitTest") }.configureEach {
    exclude(group = "org.robolectric", module = "nativeruntime-dist-compat")
}
