# JNA reflects over its own classes and over UniFFI's generated Structure and
# Callback types; R8 must not rename or remove them.
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class whisp.chat.core.** { *; }
-dontwarn java.awt.**
