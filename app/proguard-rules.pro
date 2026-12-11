# OpenCode Mobile Pro — R8 shrinking rules
# Keep JNI bridge (LocalPty native methods)
-keepclasseswithmembernames class ai.opencode.mobilepro.terminal.LocalPty {
    native <methods>;
}
# Kotlinx Serialization: keep @Serializable classes + their serializers
-keepattributes Signature, InnerClasses, EnclosingMethod
-if @kotlinx.serialization.Serializable class ai.opencode.mobilepro.** { *; }
-keep,@kotlinx.serialization.Serializable class ai.opencode.mobilepro.** {
    *** Companion;
    *** Creator;
    @kotlinx.serialization.KSerializer <fields>;
}
-keepclassmembers @kotlinx.serialization.Serializable class ai.opencode.mobilepro.** {
    public static final *** Companion;
}
# Room
-keep class * extends androidx.room.RoomDatabase { *; }
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**
-keep class **_Impl { *; }
# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keepclassmembers class okhttp3.** { *; }
# Tink (via security-crypto) references error-prone annotations at runtime checks
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.crypto.tink.**
# Keep enum values for Serialization
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }
