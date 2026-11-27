# DriveOS R8 (full mode) rules.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# kotlinx.serialization: keep generated serializers for @Serializable model classes (profile backups, nav JSON).
-keepclassmembers @kotlinx.serialization.Serializable class com.driveos.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.driveos.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.driveos.**$$serializer { *; }

# MapLibre GL Native JNI bridges & style/camera callbacks.
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.**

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
