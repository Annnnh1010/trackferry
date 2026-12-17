# TrackFerry Android Native R8 / ProGuard Rules

# Keep class/member names stable for reflection/Compose/Haze while retaining full R8 bytecode optimization
-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# Keep app entry points, JNI bridge, models & UI state
-keep class com.trackferry.nativeapp.TrackFerryApp { *; }
-keep class com.trackferry.nativeapp.MainActivity { *; }
-keep class com.trackferry.nativeapp.player.TrackFerryPlaybackService { *; }
-keep class com.trackferry.nativeapp.core.TfCoreBridge { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.trackferry.nativeapp.model.** { *; }
-keep class com.trackferry.nativeapp.widget.** { *; }

# Haze (RenderEffect / reflection / internal nodes)
-keep class dev.chrisbanes.haze.** { *; }
-dontwarn dev.chrisbanes.haze.**

# Coil (ServiceLoader / Decoder / Fetcher reflection)
-keep class coil.** { *; }
-dontwarn coil.**

# OkHttp / Okio
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Media3 ExoPlayer & Session
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Glance AppWidget & its transitive WorkManager / Room / Startup reflection
-keep class androidx.glance.** { *; }
-keep class androidx.startup.** { *; }
-keep class androidx.work.** { *; }
-keep class androidx.room.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class * extends androidx.work.ListenableWorker { *; }
-dontwarn androidx.glance.**
-dontwarn androidx.work.**
-dontwarn androidx.room.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**
