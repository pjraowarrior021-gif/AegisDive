# AegisDive R8 / ProGuard hardening rules

# Strip verbose debug logs in release builds so no sensitive state leaks to logcat
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
}

# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.aegisdive.**$$serializer { *; }
-keepclassmembers class dev.aegisdive.** {
    *** Companion;
}
-keepclasseswithmembers class dev.aegisdive.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
