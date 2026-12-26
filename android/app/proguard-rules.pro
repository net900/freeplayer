# Rhino: keeps JS sources stable; reflection and generated classes are hard to trace.
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**

# Kotlin coroutines internal service loader (optional fast path).
-dontwarn kotlinx.coroutines.**

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Coil / Media3 ship consumer rules; keep the app model package names readable in crash logs.
-keepnames class cn.freeplayer.mini.core.model.** { *; }
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Media3 loads optional HLS/progressive factories by name. Keep the concrete
# sources and extractors even under R8 full mode; the APK budget allows it.
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.exoplayer.source.** { *; }
-keep class androidx.media3.exoplayer.offline.** { *; }
-keep class androidx.media3.exoplayer.scheduler.** { *; }
-keep class androidx.media3.extractor.** { *; }
-keep class androidx.media3.datasource.** { *; }
-keep class androidx.media3.decoder.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keep class androidx.media3.container.** { *; }
-dontwarn androidx.media3.**

# Conscrypt reads the trust manager policy reflectively; R8 must keep it for ECH.
-keep class cn.freeplayer.mini.core.source.EchPolicy { *; }
-keep class cn.freeplayer.mini.core.source.EchTrustManager { *; }
