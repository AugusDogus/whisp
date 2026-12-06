# R8 rules for release builds (isMinifyEnabled + isShrinkResources).
#
# whisp-core: UniFFI's generated Kotlin (package whisp.chat.core) loads
# libwhisp_core.so through JNA, which finds Structure fields, Callback methods
# and native-mapped functions by reflection. whisp-core's consumer-rules.pro has
# the same rules; they are repeated here so the app does not depend on the
# library module keeping them.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure { public *; }
-keep class whisp.chat.core.** { *; }
-dontwarn java.awt.**

# Navigation 3 keys are restored through kotlinx.serialization.
-keepclassmembers @kotlinx.serialization.Serializable class whisp.chat.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# Firebase Messaging, CameraX, Media3, WorkManager, Coil/OkHttp, kotlinx
# serialization and coroutines ship consumer rules in their AARs/JARs; nothing
# extra is needed for them.

# Keep file and line numbers for readable stack traces (upload mapping.txt).
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
