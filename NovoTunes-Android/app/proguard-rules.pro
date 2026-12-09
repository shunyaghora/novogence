# Keep kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.novogence.novotunes.data.models.**$$serializer { *; }
-keepclassmembers class com.novogence.novotunes.data.models.** {
    *** Companion;
}
-keepclasseswithmembers class com.novogence.novotunes.data.models.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# SMBJ / BouncyCastle / ASN1 / MBassador event bus
-keepattributes Signature,EnclosingMethod,RuntimeVisibleAnnotations
-dontwarn com.hierynomus.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassy.**
-dontwarn org.slf4j.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-keep class com.hierynomus.** { *; }
-keep class org.bouncycastle.** { *; }
-keep class net.engio.mbassy.** { *; }

# JSch (SSH / SFTP)
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-keep class com.jcraft.jsch.** { *; }
