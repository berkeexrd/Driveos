import com.google.protobuf.gradle.GenerateProtoTask

plugins {
    alias(libs.plugins.driveos.android.library)
    alias(libs.plugins.driveos.hilt)
    alias(libs.plugins.room)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "com.driveos.core.data"
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

// Proto DataStore: protoc generates Java-lite + Kotlin-lite DSL into build/generated/source/proto/<variant>.
protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                register("java") { option("lite") }
                register("kotlin") { option("lite") }
            }
        }
    }
}

// Make protobuf-generated sources visible to Kotlin + KSP (Hilt/Room) — known AGP/KSP/protobuf interop gap.
androidComponents.beforeVariants { variant ->
    android.sourceSets.maybeCreate(variant.name).apply {
        val generated = layout.buildDirectory.dir("generated/source/proto/${variant.name}").get().asFile
        java.srcDir(generated.resolve("java"))
        kotlin.srcDir(generated.resolve("kotlin"))
    }
}
val kspTaskName = Regex("^ksp(.+)Kotlin$")
tasks.configureEach {
    val variant = kspTaskName.find(name)?.groupValues?.get(1) ?: return@configureEach
    dependsOn(tasks.withType<GenerateProtoTask>().matching { it.name == "generate${variant}Proto" })
}

dependencies {
    api(projects.core.model)
    implementation(libs.androidx.datastore)
    implementation(libs.protobuf.kotlin.lite)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.room.testing)
}
