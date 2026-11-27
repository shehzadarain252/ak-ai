# AK AI — ProGuard rules. Minify is OFF for v1.0.0 (see app/build.gradle.kts),
# so these rules are only a safety net for a future minified build.
-keep class com.akai.app.** { *; }
-keep class com.google.gson.** { *; }
-keepattributes Signature
-keepattributes *Annotation*
