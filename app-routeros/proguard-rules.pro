# Keep source file and line numbers for readable crash stack traces.
-keepattributes SourceFile,LineNumberTable

# mikrotik-java API reflection / command handling
-keep class me.legrange.mikrotik.** { *; }
-dontwarn me.legrange.mikrotik.**

# NanoHTTPD embedded config server
-keep class fi.iki.elonen.** { *; }
-dontwarn fi.iki.elonen.**

# Gson serialization
-keepattributes Signature
-keepattributes *Annotation*
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken