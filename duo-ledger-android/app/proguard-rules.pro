# Keep Gson DTOs and serialized field names intact under R8 minification
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses

-keep class com.duoledger.app.data.** { *; }
-keep class com.duoledger.app.capture.CaptureRulesConfig { *; }
-keep class com.duoledger.app.capture.CaptureRulesConfig$** { *; }
-keep class com.duoledger.app.capture.MusicRulesConfig { *; }
-keep class com.duoledger.app.capture.MusicRulesConfig$** { *; }
-keep class com.duoledger.app.update.ReleaseManifest { *; }

# Gson generic TypeToken support
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# Suppress benign OkHttp / Kotlin optional platform warnings
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
