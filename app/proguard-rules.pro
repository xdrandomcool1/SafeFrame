-keep class ai.onnxruntime.** { *; }
-keep class org.tensorflow.** { *; }
-keep class com.microsoft.onnxruntime.** { *; }

# TFLite support library references AutoValue annotations that are not
# shipped at runtime; R8 must not fail on the missing classes.
-dontwarn com.google.auto.value.AutoValue
-dontwarn com.google.auto.value.AutoValue$Builder

-keep class * extends androidx.lifecycle.ViewModel { *; }
-keepclassmembers class * extends androidx.lifecycle.ViewModel { *; }

# WorkManager
-keep class androidx.work.** { *; }

# OkHttp
-keepattributes Signature
-keepattributes *Annotation*
-keep class okhttp3.** { *; }
-keep interface okhttp3.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# Jetpack Compose
-keep class androidx.compose.** { *; }
-keepclassmembers class ** {
    @androidx.compose.runtime.Composable *;
}
