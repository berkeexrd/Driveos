plugins {
    alias(libs.plugins.driveos.android.application)
    alias(libs.plugins.driveos.hilt)
}

android {
    namespace = "com.driveos.automotive"

    defaultConfig {
        applicationId = "com.driveos.automotive"
        versionCode = 1
        versionName = "0.1.0"
        minSdk = 29 // AAOS / Car App Library automotive host requires API 29+
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    implementation(projects.core.model)
    implementation(projects.core.data)
    implementation(projects.core.map)
    implementation(projects.core.media)
    implementation(projects.core.vehicle)
    implementation(projects.feature.carapp)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.automotive)
    implementation(libs.androidx.core.ktx)
}
