# Keep Retrofit's reflective service interface.
-keep interface com.hans.aura.data.JellyfinApi { *; }

# Back-stack entries are persisted by class name (rememberNavBackStack uses a
# reflective NavKey serializer), so keep the nav package intact.
-keep class com.hans.aura.ui.nav.** { *; }

# kotlinx.serialization generated serializers
-keep,includedescriptorclasses class com.hans.aura.**$$serializer { *; }
-keepclassmembers class com.hans.aura.** {
    *** Companion;
}
-keepclasseswithmembers class com.hans.aura.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Home Assistant REST/WebSocket DTOs (kotlinx.serialization reflective surface)
-keep class com.hans.aura.data.ha.** { *; }
-keep class com.hans.aura.data.ha.**$$serializer { *; }

# Media3 session AIDL/callbacks are reflection-sensitive
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
