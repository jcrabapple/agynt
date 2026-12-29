# Keep kotlinx.serialization generated serializers and annotations
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class us.snakepit.agynt.**$$serializer { *; }
-keepclassmembers class us.snakepit.agynt.** { *** Companion; }
