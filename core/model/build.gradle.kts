plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.driveos.core.model"
}

dependencies {
    // Compose runtime only for @Immutable/@Stable annotations (no Compose compiler in this module).
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.runtime)
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    api(libs.javax.inject)
}
