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

    val releaseKeystorePath = System.getenv("DRIVEOS_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    val releaseKeystoreFile = releaseKeystorePath?.let(::file)?.takeIf { it.exists() }

    signingConfigs {
        if (releaseKeystoreFile != null) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = System.getenv("DRIVEOS_KEYSTORE_PASSWORD").orEmpty()
                keyAlias = System.getenv("DRIVEOS_KEY_ALIAS").orEmpty()
                keyPassword = System.getenv("DRIVEOS_KEY_PASSWORD").orEmpty()
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
