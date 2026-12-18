# Simoria — keep ARCore and JNI-facing classes
-keep class com.google.ar.core.** { *; }
-keep class com.google.ar.core.annotations.** { *; }
-dontwarn com.google.ar.core.**
-keepclasseswithmembernames class com.simoria.nativebridge.** {
    native <methods>;
}
