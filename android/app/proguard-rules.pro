# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class uk.berrie.tv.data.** { *** Companion; }
-keepclasseswithmembers class uk.berrie.tv.data.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class uk.berrie.tv.data.**$$serializer { *; }
# Tink
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
