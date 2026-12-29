# Keep kotlinx.serialization generated serializers and annotations
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class us.snakepit.agynt.**$$serializer { *; }
-keepclassmembers class us.snakepit.agynt.** { *** Companion; }

# JSch & BouncyCastle reflection-loaded crypto providers and algorithms
-keep class com.jcraft.jsch.** { *; }
-keep class com.jcraft.jsch.bc.** { *; }
-keep class com.jcraft.jsch.jce.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.crypto.** { *; }
-dontwarn org.ietf.jgss.**
-dontwarn javax.naming.**
-dontwarn com.jcraft.jzlib.**
-dontwarn com.sun.jna.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.bouncycastle.openssl.**

# Android manifest entrypoints (services, receivers, widgets)
-keep class us.snakepit.agynt.accessibility.AgyntAccessibilityService { *; }
-keep class us.snakepit.agynt.service.** { *; }
-keep class us.snakepit.agynt.widget.** { *; }
