# BouncyCastle: only certificate generation is used; silence optional JDK-only references.
-dontwarn javax.naming.**
-dontwarn org.bouncycastle.jsse.**
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
# NanoHTTPD
-keep class fi.iki.elonen.** { *; }
# kotlinx.serialization (protocol messages)
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.mirrorflow.protocol.**$$serializer { *; }
-keepclassmembers class com.mirrorflow.protocol.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }
