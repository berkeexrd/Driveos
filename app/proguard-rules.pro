# DriveOS R8 (full mode) rules. Library consumer rules cover Hilt, Room, Media3, MapLibre, Car App.
# kotlinx.serialization: keep generated serializers for @Serializable model classes (profile backups).
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class com.driveos.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.driveos.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.driveos.**$$serializer { *; }
