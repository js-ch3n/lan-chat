# Add project specific ProGuard rules here.
# -keepattributes SourceFile,LineNumberTable
# Kotlinx serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.lanchat.app.**$$serializer { *; }
-keepclassmembers class com.lanchat.app.** { *** Companion; }
-keepclasseswithmembers class com.lanchat.app.** { kotlinx.serialization.KSerializer serializer(...); }
# Ktor
-dontwarn io.netty.**
-dontwarn org.slf4j.**
-dontwarn org.eclipse.jetty.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# ZXing
-dontwarn com.google.zxing.**
