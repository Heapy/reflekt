-keep public class ReflektBootstrap { public static void main(java.lang.String[]); }
# The catalog compares qualified names with the original Kotlin names.
-keepnames class demo.**
-keepnames class shared.**
-keepnames class examples.**
-keepattributes InnerClasses,EnclosingMethod
# These two libraries are deliberately absent from the closed fixture.
-dontwarn kotlin.reflect.full.**
-dontwarn kotlin.reflect.jvm.**
-dontwarn kotlinx.reflect.lite.**
-dontwarn org.jetbrains.annotations.**
