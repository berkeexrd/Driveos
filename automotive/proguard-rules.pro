# DriveOS Automotive (AAOS) R8 (full mode) rules.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# AndroidX Car App Library / AAOS host template reflection and AIDL binders.
-keep class androidx.car.app.** { *; }
-keep class com.driveos.feature.carapp.** { *; }
-dontwarn androidx.car.app.**

# kotlinx.serialization: keep generated serializers for @Serializable model classes.
-keepclassmembers @kotlinx.serialization.Serializable class com.driveos.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.driveos.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.driveos.**$$serializer { *; }

# MapLibre GL Native JNI bridges, GeoJSON Gson TypeAdapters, and OkHttp tile transport.
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-keep class com.google.gson.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn org.maplibre.**
-dontwarn okhttp3.**
-dontwarn okio.**

# Protobuf-lite (Proto DataStore schemas).
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
    public static *** parseFrom(...);
    public static *** getDefaultInstance();
}

# Room entities, DAOs, and generated database implementations.
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep @androidx.room.Dao interface *
-keep class com.driveos.**_Impl { *; }

# Hilt / Dagger entry points and generated factories.
-keep @dagger.hilt.android.AndroidEntryPoint class *
-keep @dagger.hilt.android.HiltAndroidApp class *
-keep class dagger.hilt.** { *; }
-keep class hilt_aggregated_deps.** { *; }
