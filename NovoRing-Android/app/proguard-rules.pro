# Keep kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.novogence.novoring.ble.**$$serializer { *; }
-keepclassmembers class com.novogence.novoring.ble.** {
    *** Companion;
}
-keepclasseswithmembers class com.novogence.novoring.ble.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.novogence.novoring.data.**$$serializer { *; }
-keepclassmembers class com.novogence.novoring.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.novogence.novoring.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.novogence.novoring.gesture.**$$serializer { *; }
-keepclassmembers class com.novogence.novoring.gesture.** {
    *** Companion;
}
-keepclasseswithmembers class com.novogence.novoring.gesture.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.novogence.novoring.actions.**$$serializer { *; }
-keepclassmembers class com.novogence.novoring.actions.** {
    *** Companion;
}
-keepclasseswithmembers class com.novogence.novoring.actions.** {
    kotlinx.serialization.KSerializer serializer(...);
}
