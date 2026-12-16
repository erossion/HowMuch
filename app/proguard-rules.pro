-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Kotlinx Serialization
-keepattributes RuntimeVisibleAnnotations
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keepclassmembers class * {
    @kotlinx.serialization.SerialName <fields>;
}
-keep,includedescriptorclasses class com.howmuch.app.**$$serializer { *; }
-keepclassmembers class com.howmuch.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.howmuch.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Room entities and DAOs
-keep class com.howmuch.app.data.local.entity.** { *; }

# Keep Android service/receiver entrypoints
-keep public class * extends android.service.notification.NotificationListenerService
-keep public class * extends android.accessibilityservice.AccessibilityService
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.app.Service
-keep public class * extends androidx.work.CoroutineWorker

# OkHttp optional TLS providers
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# PDFBox-Android & Zip4j
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn net.lingala.zip4j.**
