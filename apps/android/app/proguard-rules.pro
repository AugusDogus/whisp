# whisp-core ships consumer rules for JNA and the UniFFI bindings.
# Navigation 3 keys are restored through kotlinx.serialization.
-keepclassmembers @kotlinx.serialization.Serializable class whisp.chat.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
