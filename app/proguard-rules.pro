# --- kotlinx.serialization ---
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.simplechat.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.simplechat.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.simplechat.app.**$$serializer { *; }

# --- OkHttp ---
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# --- Room ---
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# --- JNA / UniFFI bindings ---
# JNA resolves Pointer/Native/Structure fields and Library/Callback methods by
# reflection, and the generated UniFFI binding registers its native functions
# through Native.register. R8 renaming those fields/methods makes the app crash
# on startup (e.g. "Can't obtain peer field ID for class com.sun.jna.Pointer").
-dontwarn java.awt.**
-keep class com.sun.jna.** { *; }
-keep interface com.sun.jna.** { *; }
-keep class com.simplechat.core.** { *; }
