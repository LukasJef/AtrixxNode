# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class org.atrixx.node.**$$serializer { *; }
-keepclassmembers class org.atrixx.node.** { *** Companion; }
-keepclasseswithmembers class org.atrixx.node.** { kotlinx.serialization.KSerializer serializer(...); }

# commons-compress optional deps
-dontwarn org.apache.commons.compress.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
