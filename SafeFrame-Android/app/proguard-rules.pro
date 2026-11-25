# ONNX Runtime: JNI looks classes/fields up by name
-keep class ai.onnxruntime.** { *; }
-keep class com.microsoft.onnxruntime.** { *; }
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }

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

# Jetpack Compose ships its own consumer R8 rules; a blanket -keep here disabled
# shrinking and optimization of the whole UI toolkit.

# Glance creates widget action callbacks by class name (actionRunCallback<QuickActionCallback>).
-keep class * implements androidx.glance.appwidget.action.ActionCallback { <init>(); }

# osmdroid (in-app map): tile providers and overlays are found reflectively.
-keep class org.osmdroid.** { *; }
-dontwarn org.osmdroid.**

# 2.8.0: proguard-android-optimize.txt runs R8 in full mode already; these only let it do the
# last steps it otherwise skips. Repackaging is deliberately NOT enabled: several libraries
# (osmdroid tiles, ORT JNI) resolve names through the package they were compiled in.
-allowaccessmodification
-optimizationpasses 5
