# =============================================================================
# R8 / ProGuard Rules — UH Browser Release Optimization
# Preserves JNI, reflection, Room, WorkManager, Navigation, and WebView bridges
# while allowing R8 to strip dead code and optimize hot startup paths.
# =============================================================================

# Preserve line numbers for clean crash reports in Safe Mode / XCrash
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,*Annotation*,JavascriptInterface

# App WebView JavascriptInterface bridges
-keepclassmembers class app.harvester.companion.** {
    @android.webkit.JavascriptInterface <methods>;
}

# AndroidX @Keep annotation
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}

# Navigation Fragments & custom Views inflated via XML
-keep public class app.harvester.companion.** extends androidx.fragment.app.Fragment {
    public <init>();
}
-keep public class app.harvester.companion.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# WorkManager workers (CleanupWorker, UhShieldUpdateWorker, StorageMaintenanceWorker, etc.)
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.InputMerger {
    public <init>();
}

# Room optional paging suppression (Room AAR consumer rules already keep RoomDatabase, DAOs, and *_Impl)
-dontwarn androidx.room.paging.**

# GeckoView & Mozilla Android Components (targeted JNI, reflection, SnakeYAML config, and JNA keep rules)
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.geckoview.GeckoRuntime$* { *; }
-keep class org.mozilla.gecko.** { *; }
-keep class org.mozilla.thirdparty.** { *; }
-keep class org.yaml.snakeyaml.** { *; }
-keep class mozilla.components.browser.engine.gecko.** { *; }
-keep class mozilla.components.feature.addons.** { *; }
-keep class mozilla.components.support.webextensions.** { *; }
-keep class mozilla.appservices.** { *; }
-keep class com.sun.jna.** { *; }
-keepclassmembers class * implements com.sun.jna.Structure {
    public <fields>;
    public <init>(...);
}
-keepclassmembers class mozilla.components.browser.engine.gecko.GeckoEngineSession {
    *** geckoSession;
}
-dontwarn org.mozilla.geckoview.**
-dontwarn org.mozilla.gecko.**
-dontwarn org.mozilla.thirdparty.**
-dontwarn org.yaml.snakeyaml.**
-dontwarn mozilla.components.**
-dontwarn mozilla.appservices.**
-dontwarn com.sun.jna.**

# Native crash handler (XCrash)
-keep class xcrash.** { *; }
-dontwarn xcrash.**

# FFmpegKit JNI bindings
-keep class com.arthenica.ffmpegkit.** { *; }
-dontwarn com.arthenica.ffmpegkit.**

# Local Python-backed media extractor bindings (yt-dlp-android 2.0.2) & Native QuickJS runtime
-keep class dev.ffmpegkit_maintained.ytdlp.** { *; }
-dontwarn dev.ffmpegkit_maintained.ytdlp.**
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**
-keep class com.dokar.quickjs.** { *; }
-dontwarn com.dokar.quickjs.**
-keep class app.harvester.companion.core.downloads.UhAndroidJsRuntimeBridge { *; }

# NewPipeExtractor & Rhino JS interpreter
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-dontwarn org.schabi.newpipe.extractor.**

# ML Kit on-device Latin OCR and Language ID (supplements AAR consumer rules)
-keep class com.google.mlkit.vision.text.** { *; }
-keep class com.google.mlkit.nl.languageid.** { *; }
-keep class com.google.mlkit.common.internal.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.gms.**

# OkHttp / Okio / Coil optional platform providers
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.**
-dontwarn coil.**

# Media3 / ExoPlayer (relies on Media3 consumer ProGuard rules + keeps reflective factories & video renderer hooks)
-keep class androidx.media3.exoplayer.video.** { <init>(...); }
-keep class androidx.media3.exoplayer.mediacodec.** { <init>(...); }
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory { <init>(...); }
-keep class androidx.media3.session.** { *; }
-dontwarn androidx.media3.**

# Native VPN tunnel (hevtunnel) & BouncyCastle dynamic cert engine
-keep class hev.htproxy.** { *; }
-keep class com.zaneschepke.** { *; }
-keep class com.wgtunnel.** { *; }
-dontwarn org.bouncycastle.**

# LeakCanary & Shark (dev flavor optimized release builds)
-keep class leakcanary.** { *; }
-keep class shark.** { *; }
-dontwarn leakcanary.**
-dontwarn shark.**

